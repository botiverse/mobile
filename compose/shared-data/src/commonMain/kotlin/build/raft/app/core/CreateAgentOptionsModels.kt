package build.raft.app

@RaftCoreInternalApi data class SharedCreateAgentMachineOption(
    val id: String,
    val name: String,
    val status: String,
    val runtimes: List<String> = emptyList(),
    /** For the quota lines ([build.raft.app.data.canViewMachineRuntimeAccountUsage]). */
    val attachedByCurrentUser: Boolean = false,
    val creatorId: String? = null,
    /** False when the option came without the machine list (route params): the server decides. */
    val usageFactsKnown: Boolean = false,
    /** The viewer's own Computer (attached or owned, [build.raft.app.data.raftIsMyComputer]): the default prefers it. */
    val mine: Boolean = false,
    /** The note the Computer's owner wrote about it (botiverse/slock #16578). */
    val description: String? = null,
    /** Server `runtimeVersions`: runtime id -> detected CLI version (botiverse/slock #17086). */
    val runtimeVersions: Map<String, String> = emptyMap(),
    /** Raft Computer version (`computerVersion`, falling back to `daemonVersion`; botiverse/slock #18264). */
    val computerVersion: String? = null,
    /**
     * Server `runtimeDetection` (slock #16477): what the Computer last reported about detecting its
     * runtimes; null from a Computer that never reports it. The runtime field's rescan waits on it.
     */
    val runtimeDetection: build.raft.app.data.SettingsComputerRuntimeDetection? = null,
    /** Server `controlledByCurrentUser` (slock #15002); null from older servers. */
    val controlledByCurrentUser: Boolean? = null,
    /** Cloud Computer state (`MachineCloudStateFields`, slock #20235): `asleep`, `waking`, `error`, `running`, etc.; null when absent. */
    val cloudState: String? = null,
    /** False when this Computer's allowed-users list refuses the viewer (`canPlaceAgents: false`, slock #19911). */
    val canPlaceAgents: Boolean = true,
    /** Server-authoritative per-machine create-agent gate (`canCreateAgents`, slock #20326); null on older servers. */
    val canCreateAgents: Boolean? = null,
    /** True when this Computer was added by a member (`placementEditor == "attacher"`, slock #20326). */
    val isMemberOwnComputer: Boolean = false,
    /** Display name (else handle) of who attached this Computer (`creator`), for refusal copy ("lin can add you"). */
    val creatorName: String? = null,
)

/**
 * Web `useCanCreateAgents` (slock #20326): whether the viewer may create an agent somewhere on
 * this server — by their role (`createAgents`), or on at least one Computer (`canCreateAgents == true`).
 */
@RaftCoreInternalApi fun canCreateAgentsOnServer(
    canCreateAgentsByRole: Boolean,
    machines: List<SharedCreateAgentMachineOption>,
): Boolean = canCreateAgentsByRole || machines.any { it.canCreateAgents == true }

/**
 * Web `useCreateAgentMachines` (slock #20326): owners and admins see every Computer (with refusal
 * reasons on those that refuse them); a member sees only Computers the server lets them create on
 * (`canCreateAgents != false`).
 */
@RaftCoreInternalApi fun createAgentPickerMachines(
    machines: List<SharedCreateAgentMachineOption>,
    canCreateAgentsByRole: Boolean,
): List<SharedCreateAgentMachineOption> =
    if (canCreateAgentsByRole) machines else machines.filter { it.canCreateAgents != false }

@RaftCoreInternalApi data class SharedCreateAgentRuntimeModelOption(
    val id: String,
    val label: String,
    val verified: String? = null,
    /** Null: not reported; empty: the model takes no reasoning effort ([build.raft.app.data.RuntimeModelInfo]). */
    val supportedReasoningEfforts: List<String>? = null,
    val defaultReasoningEffort: String? = null,
    /** Server-served model brand icon (`#oar-raft:#136`), if provided. */
    val icon: build.raft.app.model.BrandIcon? = null
)

@RaftCoreInternalApi data class SharedCreateAgentRuntimeModelCatalog(
    val models: List<SharedCreateAgentRuntimeModelOption>,
    val defaultModel: String? = null
)
