package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.dispatch
import androidx.compose.runtime.*
import build.raft.app.data.*
import build.raft.app.members.createdAgentMemberProfile
import build.raft.app.members.takenAgentNames
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import kotlinx.coroutines.launch

/**
 * A Computer card's ⋯ → Create agent (web `RackRowMenu`, the Computer page's `machine.detail.create`):
 * the canonical create form with [machineId] preselected (the card offers it only while the computer
 * is online; should it drop offline meanwhile, the form picks as usual). The user may change the
 * computer. Built like
 * [ChannelMembersCreateAgentDialog] without the channel join: [onCreated] gets where the new agent
 * lands ([CreatedAgentLanding]) after the create succeeded (the caller closes the dialog, refreshes
 * and lands it).
 */
@Composable
internal fun RaftComputerCreateAgentDialog(
    owner: AuthenticatedRouteOwner,
    machineId: String,
    authority: AuthenticatedRouteAuthorityGateway,
    computersStore: SharedComputersStore,
    formStore: SharedCreateAgentFormStore,
    membersStore: SharedServerMembersStore,
    onDismiss: () -> Unit,
    onCreated: (CreatedAgentLanding) -> Unit,
    /** The no-computer dialog's "Add Computer"; null hides it. */
    onAddComputer: (() -> Unit)? = null,
    /** The server's plan from the session, for the agent limit when billing can't be read. */
    serverPlan: String? = null,
    /** "Upgrade for more" in the agent-limit banner; null leaves it as text. */
    onUpgrade: (() -> Unit)? = null,
    /** Like [onUpgrade], carrying the agent name for Pro seat requests. */
    onUpgradeWithAgentName: ((String) -> Unit)? = null,
    /** False for a non-admin member creating on Computers only (no hosted runtime, filtered picker; slock #20326). */
    canCreateAgentsByRole: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val picker by remember(computersStore, owner) {
        computersStore.computerPickerSliceFlow(owner.serverId)
    }.collectAsState(SharedComputersPickerSlice())
    // A suggested name avoids the @names already used on this server.
    val serverMembers by remember(membersStore, owner) {
        membersStore.serverMembersEntryFlow(owner)
    }.collectAsState(remember(membersStore, owner) { membersStore.currentServerMembersEntry(owner) })
    var billing by remember(owner) { mutableStateOf<CreateAgentBilling?>(null) }
    LaunchedEffect(owner) {
        val receipt = authority.capture(owner) ?: return@LaunchedEffect
        val loaded = loadCreateAgentBilling(authority.networkClient(receipt))
        if (authority.isCurrent(receipt)) billing = loaded
    }
    val agentLimit =
        createAgentLimit(
            billing = billing,
            serverPlan = serverPlan,
            serverAgentCount = serverMembers.members.count { it.kind == MemberKind.Agent },
        )
    var submitting by remember(owner) { mutableStateOf(false) }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    val failedLabel = stringResource(Res.string.common_error)
    LaunchedEffect(owner) {
        computersStore.dispatch(SharedComputersIntent.EnsureComputerPicker(owner.serverId, DataRequestPriority.Visible))
    }
    fun submit(request: SharedCreateAgentDialogSubmit) {
        if (submitting) return
        submitting = true
        error = null
        scope.launch {
            try {
                val receipt = authority.capture(owner)
                if (receipt == null) {
                    error = failedLabel
                    return@launch
                }
                val client = authority.networkClient(receipt)
                val coordinator =
                    SharedCreateAgentCoordinator(
                        RaftAgentsApiClient(RaftAgentsNetworkApi(client)),
                        RaftComputersApiClient(RaftComputersNetworkApi(client)),
                    )
                val result = coordinator.createAgent(request.toCreateAgentRequest())
                if (!authority.isCurrent(receipt)) return@launch
                if (result !is DataResult.Content) {
                    // The server's words when it gave a reason (a model no longer offered, one set by an admin).
                    error = (result as? DataResult.Error)?.error?.let { createAgentFallbackErrorText(it, failedLabel) } ?: failedLabel
                    return@launch
                }
                formStore.rememberCreatedAgent(owner.serverId, request)
                val profile =
                    createdAgentMemberProfile(result.data, request, picker.machines, currentUserId = owner.accountId)
                        .copy(serverId = ServerId(owner.serverId))
                // Last: the caller's dismissal cancels this scope.
                onCreated(createdAgentLanding(request, profile))
            } finally {
                submitting = false
            }
        }
    }
    val visibleMachines =
        remember(picker.machines, canCreateAgentsByRole) {
            createAgentPickerMachines(picker.machines, canCreateAgentsByRole)
        }
    SharedCreateAgentDialog(
        offersHosting = canCreateAgentsByRole,
        submitting = submitting,
        errorMessage = error,
        initialComputer = machineId,
        machines = visibleMachines,
        machinesLoading = picker.initialLoadInFlight,
        machinesErrorMessage = if (picker.initialLoadError != null) failedLabel else null,
        onMachinesRetry = { computersStore.dispatch(SharedComputersIntent.RefreshComputerPicker(owner.serverId, DataRequestPriority.Visible)) },
        createAgentFormStore = formStore,
        createAgentServerId = owner.serverId,
        takenAgentNames = serverMembers.members.takenAgentNames(),
        currentAgentCount = agentLimit.usage,
        maxAgents = agentLimit.limit,
        limitPlanLabel = agentLimit.planLabel,
        seatLimit = agentLimit.seatState,
        onUpgrade = onUpgrade,
        onUpgradeWithAgentName = onUpgradeWithAgentName,
        onAddComputer = onAddComputer.takeIf { picker.canAddComputer ?: canCreateAgentsByRole },
        onDismiss = { if (!submitting) onDismiss() },
        onSubmit = { submit(it) },
    )
}
