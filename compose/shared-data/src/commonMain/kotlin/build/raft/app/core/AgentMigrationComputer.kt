package build.raft.app

import build.raft.app.data.ComputerReadinessSnapshot
import build.raft.app.data.ComputerSizeStatus

/**
 * A computer the migration can name or target (from the server's machine list), with what the
 * target list says about it (web AgentMigrationDialog `TargetComputerList`): its free memory and
 * disk (reported only while online), how many agents it has, its runtimes, owner name, readiness,
 * and the facts deciding whether the viewer may read its runtime usage.
 */
@RaftCoreInternalApi
data class AgentMigrationComputer(
    val id: String,
    val name: String,
    val isComputer: Boolean,
    val online: Boolean = false,
    val offline: Boolean = false,
    val lastHeartbeat: String? = null,
    /** Server `agentCount`: active agents on it; null when not known. */
    val agentCount: Int? = null,
    val diskStatus: ComputerSizeStatus? = null,
    val memoryStatus: ComputerSizeStatus? = null,
    val attachedByCurrentUser: Boolean = false,
    val creatorUserId: String? = null,
    /** The viewer's own Computer (attached or owned, [build.raft.app.data.raftIsMyComputer]): listed first. */
    val mine: Boolean = false,
    /** The note the Computer's owner wrote about it (botiverse/slock #16578). */
    val description: String? = null,
    /** Reported runtimes on this Computer (`ComputerSummary.runtimes`, slock #17635). */
    val runtimes: List<String> = emptyList(),
    /** Display name (else handle) of the Computer's owner (never creator) — shown muted beside others' computers. */
    val ownerName: String? = null,
    /** True when this Computer has no owner (`ownerUserId == null`), showing "Public (no owner)" or "No owner" when [hasAllowedUsersList] is true (slock #17656 / #20374). */
    val isPublic: Boolean = false,
    /** True when this Computer's placement is limited to a list (`allowedUserIds != null`, including `[]`, slock #20374). */
    val hasAllowedUsersList: Boolean = false,
    /** Desktop "This device" pin/badge support (always false when not correlated to this device). */
    val isThisDevice: Boolean = false,
    /** Server `readiness` projection (`ComputerSummary.readiness`) for struck-through runtime marks. */
    val readiness: ComputerReadinessSnapshot? = null,
    /** True when `runtimeDetection.status == Pending` (used by 404 local fallback reason). */
    val runtimeDetectionPending: Boolean = false,
    /** Session-observed offline timestamp ms (`SharedComputersServerSlice.offlineObservedAtMs[id]`). */
    val offlineObservedAtMs: Long? = null,
    /** False when this Computer's allowed-users list refuses the viewer (`canPlaceAgents: false`, slock #19911). */
    val canPlaceAgents: Boolean = true,
)
