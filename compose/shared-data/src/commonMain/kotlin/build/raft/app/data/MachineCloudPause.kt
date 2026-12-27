package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.SharedCreateAgentMachineOption
import build.raft.app.resources.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.compose.resources.StringResource

/**
 * How long a Start that asked a wake keeps an `asleep` Cloud Computer reading [MachineCloudPause.Waking]
 * locally: matches the server's bound for the Start it remembered (`CLOUD_COMPUTER_PENDING_START_MS`,
 * web `CLOUD_WAKE_ASKED_MS`, slock #20235).
 */
@RaftCoreInternalApi const val CLOUD_WAKE_ASKED_MS: Long = 6L * 60_000L

/**
 * How a Cloud Computer that is not connected reads instead of "offline" (web `MachineCloudPause`,
 * `docs/contracts/cloud-computer.md` "Asleep is not offline", slock #20235):
 * - [Asleep]: Start wakes it, so Start stays and replaces Stop; no offline card.
 * - [Waking]: on its way back (or a Start was remembered via `409 machine_offline` + `startPending: true`);
 *   Start shows disabled reading "Computer is waking…"; no offline card.
 * - [Error]: shown as any ordinary offline Computer (offline card, Stop, no Start).
 */
@RaftCoreInternalApi enum class MachineCloudPause {
    Asleep,
    Waking,
    Error,
}

/** True when [this] is [MachineCloudPause.Asleep] or [MachineCloudPause.Waking] (not offline). */
@RaftCoreInternalApi val MachineCloudPause?.isCloudAsleepOrWaking: Boolean
    get() = this == MachineCloudPause.Asleep || this == MachineCloudPause.Waking

/**
 * What an agent's Computer not being connected is, for its status (web `AgentComputerHold`,
 * slock #20235): connected ([None]), ordinary offline or Cloud Computer `error` ([Offline]),
 * or a Cloud Computer [Asleep] / [Waking].
 */
@RaftCoreInternalApi enum class AgentComputerHold {
    None,
    Offline,
    Asleep,
    Waking,
}

/** `AgentComputerHold` of a machine row's facts: a Cloud Computer in `error` holds its agents as any offline Computer does. */
@RaftCoreInternalApi fun agentComputerHold(
    computerOffline: Boolean,
    cloudPause: MachineCloudPause?,
): AgentComputerHold =
    when {
        !computerOffline -> AgentComputerHold.None
        cloudPause == MachineCloudPause.Asleep -> AgentComputerHold.Asleep
        cloudPause == MachineCloudPause.Waking -> AgentComputerHold.Waking
        else -> AgentComputerHold.Offline
    }

/** Localized status label resource for a held agent whose Computer is not connected; null for [AgentComputerHold.None]. */
@RaftCoreInternalApi val AgentComputerHold.statusLabelRes: StringResource?
    get() =
        when (this) {
            AgentComputerHold.None -> null
            AgentComputerHold.Offline -> Res.string.agent_status_computer_offline
            AgentComputerHold.Asleep -> Res.string.agent_status_computer_asleep
            AgentComputerHold.Waking -> Res.string.agent_status_computer_waking
        }

/**
 * Which runtime controls an agent offers (web `AgentRuntimeControls` in `utils/agentBlockedState.ts`,
 * slock #20235): shared across profile header, overflow menu, Now card, Actions card, and Members row menu.
 */
@RaftCoreInternalApi data class AgentRuntimeControls(
    val start: Boolean,
    val startDisabled: Boolean = false,
    val stop: Boolean,
    val restartReset: Boolean,
) {
    val startStop: Boolean get() = start || stop
    val any: Boolean get() = start || stop || restartReset
}

/**
 * Web `agentRuntimeControls` (`utils/agentBlockedState.ts`, slock #20235):
 * - Connected Computer: Start while not running, Stop while running, Restart / Reset offered.
 * - Ordinary offline Computer or Cloud Computer in `error`: no Start, no Restart / Reset; Stop stays
 *   for an agent a person did not stop (`!stoppedByPerson`), or while it still counts as running.
 * - Cloud Computer `asleep`: Start stays (taking Stop's place for an offline agent), no Restart / Reset.
 * - Cloud Computer `waking` (or after `startPending: true`): Start shows disabled (`startDisabled`),
 *   no Stop for an offline agent, no Restart / Reset.
 * - [online] == null (presence not yet known): neither Start nor Stop when connected or cloud-paused.
 */
@RaftCoreInternalApi fun agentRuntimeControls(
    canControl: Boolean,
    canStop: Boolean,
    online: Boolean?,
    computerOffline: Boolean,
    stoppedByPerson: Boolean,
    cloudPause: MachineCloudPause? = null,
): AgentRuntimeControls {
    val effectivePause =
        if (computerOffline && cloudPause.isCloudAsleepOrWaking) cloudPause else null
    val start = canControl && online == false && (!computerOffline || effectivePause != null)
    val startDisabled = start && effectivePause == MachineCloudPause.Waking
    val stop =
        canControl &&
            canStop &&
            (online == true || (computerOffline && effectivePause == null && !stoppedByPerson && !start))
    return AgentRuntimeControls(
        start = start,
        startDisabled = startDisabled,
        stop = stop,
        restartReset = canControl && !computerOffline,
    )
}

/**
 * Web `machineCloudPauseOf` (`store/machineCloudPause.ts`, slock #20235): reads a Cloud Computer's
 * `cloudState` before the connection status. Only applies while [status] is [ComputerStatus.Offline]:
 * `asleep` (upgraded to `waking` for [CLOUD_WAKE_ASKED_MS] after a `startPending` refusal), `waking`,
 * and `error`. Null for connected machines, ordinary Computers, `running`, or unknown states.
 */
@RaftCoreInternalApi fun machineCloudPauseOf(
    status: ComputerStatus,
    cloudState: String?,
    wakeAskedAtMs: Long? = null,
    nowMs: Long = defaultNowMillis(),
): MachineCloudPause? {
    if (status != ComputerStatus.Offline) return null
    return when (cloudState?.trim()?.lowercase()) {
        "waking" -> MachineCloudPause.Waking
        "error" -> MachineCloudPause.Error
        "asleep" ->
            if (wakeAskedAtMs != null && nowMs - wakeAskedAtMs < CLOUD_WAKE_ASKED_MS) {
                MachineCloudPause.Waking
            } else {
                MachineCloudPause.Asleep
            }
        else -> null
    }
}

/** Wire-status overload of [machineCloudPauseOf] (`"offline"` -> [ComputerStatus.Offline]). */
@RaftCoreInternalApi fun machineCloudPauseOfWire(
    status: String?,
    cloudState: String?,
    wakeAskedAtMs: Long? = null,
    nowMs: Long = defaultNowMillis(),
): MachineCloudPause? =
    machineCloudPauseOf(
        status = ComputerStatus.fromWire(status),
        cloudState = cloudState,
        wakeAskedAtMs = wakeAskedAtMs,
        nowMs = nowMs,
    )

@RaftCoreInternalApi fun ComputerSummary?.cloudPause(
    wakeAskedAtMs: Long? = null,
    nowMs: Long = defaultNowMillis(),
): MachineCloudPause? =
    this?.let { machineCloudPauseOf(it.status, it.cloudState, wakeAskedAtMs, nowMs) }

@RaftCoreInternalApi fun SharedCreateAgentMachineOption?.cloudPause(
    wakeAskedAtMs: Long? = null,
    nowMs: Long = defaultNowMillis(),
): MachineCloudPause? =
    this?.let { machineCloudPauseOfWire(it.status, it.cloudState, wakeAskedAtMs, nowMs) }

/**
 * Per-machine client-clock timestamp (ms) when the server answered a Start on this device with
 * `409 machine_offline` + `startPending: true` (web `useCloudWakeAskedStore`, slock #20235).
 * Client-only and never cleared: it only applies while the Computer is not connected and the list
 * still says `asleep`, for [CLOUD_WAKE_ASKED_MS] (6 minutes).
 */
@RaftCoreInternalApi object CloudComputerWakeAskedStore {
    private val _askedAtMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    val askedAtMs: StateFlow<Map<String, Long>> = _askedAtMs.asStateFlow()

    fun noteWakeAsked(machineId: String?, nowMs: Long = defaultNowMillis()) {
        val cleanId = machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        _askedAtMs.update { current -> current + (cleanId to nowMs) }
    }

    fun askedAtMs(machineId: String?): Long? {
        val cleanId = machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return _askedAtMs.value[cleanId]
    }

    fun resetForTests() {
        _askedAtMs.value = emptyMap()
    }
}
