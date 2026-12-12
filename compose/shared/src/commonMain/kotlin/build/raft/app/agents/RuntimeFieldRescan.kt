package build.raft.app

import build.raft.app.resources.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ComputerRuntimeRescanResult
import build.raft.app.data.SettingsComputerRuntimeDetection
import build.raft.app.data.SharedCreateAgentFormStore
import build.raft.app.data.SettingsComputerRuntimeDetectionStatus
import build.raft.app.data.canRescanComputerRuntimes
import build.raft.app.data.isComputerRuntimeRescanController
import build.raft.app.data.runtimeform.v2.ParsedRuntimeFormV2
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loaded
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftTooltip

/** Web `agent.runtimeConfig.rescanRuntimesAria`'s button: the runtime field's ↻ (slock #18922). */
internal const val RUNTIME_FIELD_RESCAN_TAG = "runtime-field-rescan"

/**
 * What the runtime field's ↻ knows about the agent's (or the selected) Computer: whether it is
 * online, what it last reported about detecting its runtimes (null from a Computer that never
 * reports it), and whether the viewer controls it (web `isMachineController`).
 */
internal data class RuntimeRescanMachine(
    val machineId: String,
    val online: Boolean,
    val runtimeDetection: SettingsComputerRuntimeDetection?,
    val controller: Boolean,
)

/** A Computer's facts as the ↻ reads them, for the viewer [currentUserId]. */
internal fun runtimeRescanMachineOf(
    machineId: String,
    online: Boolean,
    runtimeDetection: SettingsComputerRuntimeDetection?,
    controlledByCurrentUser: Boolean?,
    attachedByCurrentUser: Boolean,
    creatorId: String?,
    currentUserId: String?,
): RuntimeRescanMachine =
    RuntimeRescanMachine(
        machineId = machineId,
        online = online,
        runtimeDetection = runtimeDetection,
        controller =
            isComputerRuntimeRescanController(
                controlledByCurrentUser = controlledByCurrentUser,
                attachedByCurrentUser = attachedByCurrentUser,
                creatorId = creatorId,
                currentUserId = currentUserId,
            ),
    )

/** The create dialog's selected Computer, as the ↻ reads it. */
internal fun SharedCreateAgentMachineOption.runtimeRescanMachine(currentUserId: String?): RuntimeRescanMachine =
    runtimeRescanMachineOf(
        machineId = id,
        online = status == "online",
        runtimeDetection = runtimeDetection,
        controlledByCurrentUser = controlledByCurrentUser,
        attachedByCurrentUser = attachedByCurrentUser,
        creatorId = creatorId,
        currentUserId = currentUserId,
    )

/** Who is looking, for the ↻'s gate: their user id, and whether they hold `editMachines` here. */
internal data class RuntimeRescanViewer(val currentUserId: String? = null, val canEditMachines: Boolean = false)

/** The signed-in viewer on [serverId], read once from [formStore]; nobody (no ↻ by role) until it is. */
@Composable
internal fun rememberRuntimeRescanViewer(formStore: SharedCreateAgentFormStore?, serverId: String): RuntimeRescanViewer {
    val cleanServerId = serverId.trim()
    var viewer by remember(formStore, cleanServerId) { mutableStateOf(RuntimeRescanViewer()) }
    LaunchedEffect(formStore, cleanServerId) {
        val store = formStore ?: return@LaunchedEffect
        if (cleanServerId.isEmpty()) return@LaunchedEffect
        viewer = RuntimeRescanViewer(currentUserId = store.currentUserId(), canEditMachines = store.canEditMachines(cleanServerId))
    }
    return viewer
}

/** The ↻'s request through the create-agent form store: `POST …/runtimes/rescan` on [serverId]. */
internal fun SharedCreateAgentFormStore.runtimeRescanRequest(serverId: String): (suspend (machineId: String) -> ComputerRuntimeRescanResult)? {
    val cleanServerId = serverId.trim()
    if (cleanServerId.isEmpty()) return null
    return { machineId -> rescanMachineRuntimes(cleanServerId, machineId) }
}

/** The runtime field's ↻ as the field draws it: null [onRescan] draws none. */
internal data class RuntimeFieldRescan(
    val onRescan: (() -> Unit)?,
    val rescanning: Boolean,
)

/** The model choices of [form]: the option sources that fill its `model` field (web pointer `/model`). */
internal fun runtimeFormV2ModelSourceIds(form: ParsedRuntimeFormV2): List<String> =
    form.optionSources.values.filter { it.key == "model" }.map { it.sourceId }

/** What a pressed ↻ does about the model list now ([runtimeFieldRescanModelReload]). */
internal sealed interface RuntimeFieldRescanModelReload {
    /** Nothing yet: still detecting, the form not in, or a model list already on its way. */
    data object Wait : RuntimeFieldRescanModelReload

    /** The press is over without an answer worth a reload (refused, never sent). */
    data object Drop : RuntimeFieldRescanModelReload

    /** Ask for these model sources again, with `refresh=1`. */
    data class Send(val sourceIds: List<String>) : RuntimeFieldRescanModelReload
}

/**
 * Web `useRuntimeFormRescan`'s model refresh (slock #18922): once the Computer has answered and
 * finished detecting, the model list is asked again with `?refresh=1`, so a model a new CLI lists
 * shows. Not after a press the server refused or never got. A Computer that did not answer in time
 * may still have detected again, so the wait running out sends it too. It waits until the form is
 * in ([form] non-null, [canRefresh]) and none of its model sources is already being fetched: a
 * reload asked for meanwhile would be skipped, and the first load may predate the new CLI.
 */
internal fun runtimeFieldRescanModelReload(
    rescanning: Boolean,
    refused: Boolean,
    form: ParsedRuntimeFormV2?,
    canRefresh: Boolean,
    refreshing: Set<String>,
): RuntimeFieldRescanModelReload {
    if (rescanning) return RuntimeFieldRescanModelReload.Wait
    if (refused) return RuntimeFieldRescanModelReload.Drop
    if (form == null || !canRefresh) return RuntimeFieldRescanModelReload.Wait
    val sourceIds = runtimeFormV2ModelSourceIds(form)
    if (sourceIds.any { it in refreshing }) return RuntimeFieldRescanModelReload.Wait
    return RuntimeFieldRescanModelReload.Send(sourceIds)
}

/**
 * The runtime field's ↻ on the agent forms (web `useRuntimeFormRescan`, slock #18922): create and
 * Edit runtime config. Offered while [machine] is online to whoever the rescan route lets ask (its
 * controller, or [canEditMachines]); otherwise none.
 *
 * Busy from the press until the Computer has answered and finished detecting (the 200 is not the
 * answer: its `runtimeDetection` changing is; an older Computer that never reports it is done when
 * the 10 s wait runs out). The runtime list follows on its own: the Computer's capabilities push
 * refreshes the machine list, which reloads the runtime options. The model sources of [loaded] are
 * then asked again through [sourceRefresh] with `refresh=1` ([runtimeFieldRescanModelReload]).
 */
@Composable
internal fun rememberRuntimeFieldRescan(
    machine: RuntimeRescanMachine?,
    canEditMachines: Boolean,
    request: (suspend (machineId: String) -> ComputerRuntimeRescanResult)?,
    loaded: RuntimeFormV2Loaded?,
    sourceRefresh: RuntimeFormV2SourceRefresh?,
): RuntimeFieldRescan {
    val machineId = machine?.machineId
    val detection = machine?.runtimeDetection
    val latestRequest by rememberUpdatedState(request)
    val onRescan: (suspend () -> ComputerRuntimeRescanResult)? =
        if (machineId != null && request != null) {
            suspend { latestRequest?.invoke(machineId) ?: ComputerRuntimeRescanResult.NotSent }
        } else {
            null
        }
    val controller =
        rememberComputerRuntimeRescanController(
            machineId = machineId.orEmpty(),
            answerKey = computerRuntimeDetectionAnswerKey(detection),
            // An older Computer reports no detection: the wait running out is done (and refreshes the models).
            answers = detection != null,
            onRescan = onRescan,
        )
    val allowed =
        machine != null &&
            controller != null &&
            canRescanComputerRuntimes(online = machine.online, canEditMachines = canEditMachines, controller = machine.controller)
    val state = controller?.state ?: ComputerRuntimeRescanState.Idle
    val rescanning = state == ComputerRuntimeRescanState.Running || detection?.status == SettingsComputerRuntimeDetectionStatus.Pending
    // The request refused or never sent; a Computer that did not answer in time may still have detected again.
    val refused = state is ComputerRuntimeRescanState.Failed && state.error != ComputerRuntimeRescanError.NoResult

    // Set by a press, cleared once its model refresh is sent (or the press was refused).
    var awaitingModels by remember(machineId) { mutableStateOf(false) }
    val latestSourceRefresh by rememberUpdatedState(sourceRefresh)
    val refreshing = sourceRefresh?.refreshing.orEmpty()
    LaunchedEffect(awaitingModels, rescanning, refused, loaded, sourceRefresh != null, refreshing) {
        if (!awaitingModels) return@LaunchedEffect
        when (val next = runtimeFieldRescanModelReload(rescanning, refused, loaded?.form, latestSourceRefresh != null, refreshing)) {
            RuntimeFieldRescanModelReload.Wait -> Unit
            RuntimeFieldRescanModelReload.Drop -> awaitingModels = false
            is RuntimeFieldRescanModelReload.Send -> {
                awaitingModels = false
                val refresh = latestSourceRefresh ?: return@LaunchedEffect
                next.sourceIds.forEach(refresh.onRefresh)
            }
        }
    }
    return RuntimeFieldRescan(
        onRescan =
            if (allowed) {
                {
                    awaitingModels = true
                    controller?.rescan()
                }
            } else {
                null
            },
        rescanning = allowed && rescanning,
    )
}

/**
 * The ↻ at the end of the Runtime label (web RuntimeConfigFields `labelAccessory`): a ghost row
 * action, spinning and disabled while the Computer detects.
 */
@Composable
internal fun RuntimeFieldRescanButton(rescan: RuntimeFieldRescan) {
    val onRescan = rescan.onRescan ?: return
    // The tooltip wraps the button (not RaftIconButton's own), so the tag and the enabled state sit
    // on the clickable node.
    RaftTooltip(text = stringResource(Res.string.agent_create_runtime_rescan_tooltip)) {
        RaftIconButton(
            onClick = { if (!rescan.rescanning) onRescan() },
            tooltip = null,
            contentDescription = stringResource(Res.string.agent_create_runtime_rescan_label),
            modifier = Modifier.testTag(RUNTIME_FIELD_RESCAN_TAG),
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Sm,
            enabled = !rescan.rescanning,
            loading = rescan.rescanning,
        ) {
            RaftSlotIcon(RaftLucideIconName.RefreshCw)
        }
    }
}
