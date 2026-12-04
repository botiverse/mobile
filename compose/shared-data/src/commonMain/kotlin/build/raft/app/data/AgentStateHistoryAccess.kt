package build.raft.app.data

import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.serverRoleCanViewAdministrationSettings

/**
 * Pure access, eligibility, and list-state rules for agent state-history read grants.
 *
 * The server enforces these rules on `/api/servers/:id/agent-state-history`; this module keeps
 * the client from issuing requests or offering actions the server refuses:
 * - An agent's profile shows "State history access" to a server owner or admin (list, add reader,
 *   revoke, read log) and to the agent's human creator (list, revoke, read log; no add). Nobody
 *   else, never a Guest.
 * - Settings > Administration lists every grant and read log entry on the server for owners and
 *   admins only.
 * - Only live, ordinary agents of the server may be a grant's reader or target: not archived,
 *   not removed from member lists, not a personal assistant, not an App Bot, and never a self-pair.
 */

data class AgentStateReadAgentRef(
    val id: String,
    val name: String,
)

data class AgentStateReadGrantedBy(
    val id: String,
    val name: String,
)

data class AgentStateReadGrant(
    val id: String,
    val reader: AgentStateReadAgentRef,
    val target: AgentStateReadAgentRef,
    val grantedBy: AgentStateReadGrantedBy?,
    val grantedAt: String,
)

data class AgentStateReadGrantCreated(
    val grant: AgentStateReadGrant,
    val created: Boolean,
)

enum class AgentStateReadGrantRevokeOutcome {
    Revoked,
    Gone,
}

data class AgentStateReadLogEntry(
    val id: String,
    val reader: AgentStateReadAgentRef,
    val target: AgentStateReadAgentRef,
    val from: String,
    val to: String,
    val eventCount: Int,
    val readAt: String,
)

data class AgentStateReadLogCursor(
    val readAt: String,
    val id: String,
)

data class AgentStateReadLogPage(
    val reads: List<AgentStateReadLogEntry>,
    val nextBefore: AgentStateReadLogCursor?,
)

data class StateHistoryAgent(
    val id: String,
    val name: String = "",
    val displayName: String? = null,
    val serverId: String? = null,
    val creatorType: String? = null,
    val creatorId: String? = null,
    val deletedAt: String? = null,
    val inMemberLists: Boolean? = null,
    val assistantOwnerUserId: String? = null,
    val managedByAppInstallId: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: name
}

/** What the agent profile's State history access section lets this viewer do. */
enum class StateHistorySectionAccess {
    Manage,
    Revoke,
}

/** Load state of one list (grants or read log) in the section. */
enum class StateHistoryLoadStatus {
    Loading,
    Ready,
    Failed,
    Forbidden,
}

/** Known server refusal reasons for `POST /api/servers/:id/agent-state-history/grants`. */
enum class StateHistoryGrantRefusalKind {
    NotGrantable,
    SelfPair,
    Forbidden,
}

/** A live, ordinary agent that the server accepts as a grant's reader or target. */
fun isStateHistoryGrantable(agent: StateHistoryAgent): Boolean =
    agent.deletedAt.isNullOrBlank() &&
        agent.inMemberLists != false &&
        agent.assistantOwnerUserId.isNullOrBlank() &&
        agent.managedByAppInstallId.isNullOrBlank()

/**
 * Profile section access for [agent]: [StateHistorySectionAccess.Manage] for an owner or admin,
 * [StateHistorySectionAccess.Revoke] for its human creator, and null for anyone else (a Guest
 * even if they created it, another member, an agent the server will not grant on, or a bounded
 * public projection of another server's agent).
 */
fun stateHistorySectionAccess(
    role: String?,
    userId: String?,
    agent: StateHistoryAgent,
    boundedProjection: Boolean,
): StateHistorySectionAccess? {
    val normalizedRole = role?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (normalizedRole == "guest" || boundedProjection) return null
    if (!isStateHistoryGrantable(agent)) return null
    if (serverRoleCanViewAdministrationSettings(normalizedRole)) return StateHistorySectionAccess.Manage
    val normalizedCreatorType = agent.creatorType?.trim()?.lowercase()
    val cleanUserId = userId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanCreatorId = agent.creatorId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanUserId != null &&
        (normalizedCreatorType == "user" || normalizedCreatorType == "human") &&
        cleanCreatorId == cleanUserId
    ) {
        return StateHistorySectionAccess.Revoke
    }
    return null
}

/**
 * Whether the profile section should render once its lists answer:
 * - Never after a 403 (`Forbidden`) on either list.
 * - For an owner or admin (`Manage`), otherwise always shown (so they can Add reader).
 * - For the target agent's creator (`Revoke`), hidden while either list is still loading, shown
 *   if either list failed so they can retry, and hidden when both lists answered empty (for
 *   example, the reader's creator viewing the reader's profile).
 */
fun stateHistorySectionShown(
    access: StateHistorySectionAccess,
    grantsStatus: StateHistoryLoadStatus,
    readsStatus: StateHistoryLoadStatus,
    grantCount: Int,
    readCount: Int,
): Boolean {
    if (grantsStatus == StateHistoryLoadStatus.Forbidden || readsStatus == StateHistoryLoadStatus.Forbidden) {
        return false
    }
    if (access == StateHistorySectionAccess.Manage) return true
    if (grantsStatus == StateHistoryLoadStatus.Loading || readsStatus == StateHistoryLoadStatus.Loading) {
        return false
    }
    if (grantsStatus == StateHistoryLoadStatus.Failed || readsStatus == StateHistoryLoadStatus.Failed) {
        return true
    }
    return grantCount > 0 || readCount > 0
}

/** Settings > Administration server-wide grants & read log visibility: owners and admins only. */
fun canSeeServerStateHistoryGrants(role: String?): Boolean =
    serverRoleCanViewAdministrationSettings(role)

/** Grants that let another agent read [targetId]'s state history. */
fun grantsOnTarget(
    grants: List<AgentStateReadGrant>,
    targetId: String,
): List<AgentStateReadGrant> =
    grants.filter { it.target.id == targetId }

/** Whether a live grant already lets [readerId] read [targetId]. */
fun hasStateReadGrant(
    grants: List<AgentStateReadGrant>,
    readerId: String,
    targetId: String,
): Boolean =
    grants.any { it.reader.id == readerId && it.target.id == targetId }

/**
 * Candidate readers: grantable, on [serverId], not [targetId], and (when [targetId] is chosen)
 * not already granted read access to [targetId].
 */
fun stateReaderCandidates(
    agents: List<StateHistoryAgent>,
    serverId: String,
    targetId: String?,
    grants: List<AgentStateReadGrant>,
): List<StateHistoryAgent> {
    val cleanTargetId = targetId?.trim()?.takeIf { it.isNotEmpty() }
    return agents.filter { agent ->
        isStateHistoryGrantable(agent) &&
            (agent.serverId.isNullOrBlank() || agent.serverId == serverId) &&
            agent.id != cleanTargetId &&
            !(cleanTargetId != null && hasStateReadGrant(grants, agent.id, cleanTargetId))
    }
}

/** Candidate targets: grantable, on [serverId], and not [readerId]. */
fun stateTargetCandidates(
    agents: List<StateHistoryAgent>,
    serverId: String,
    readerId: String?,
): List<StateHistoryAgent> {
    val cleanReaderId = readerId?.trim()?.takeIf { it.isNotEmpty() }
    return agents.filter { agent ->
        isStateHistoryGrantable(agent) &&
            (agent.serverId.isNullOrBlank() || agent.serverId == serverId) &&
            agent.id != cleanReaderId
    }
}

/** Inserts [grant] into [grants] once (re-granting an existing pair returns the same grant id). */
fun withStateReadGrant(
    grants: List<AgentStateReadGrant>,
    grant: AgentStateReadGrant,
): List<AgentStateReadGrant> =
    if (grants.any { it.id == grant.id }) grants.toList() else grants + grant

/** Appends [page] to [current], deduplicating by read id. */
fun appendStateReads(
    current: List<AgentStateReadLogEntry>,
    page: List<AgentStateReadLogEntry>,
): List<AgentStateReadLogEntry> {
    val seen = current.mapTo(HashSet(current.size)) { it.id }
    val out = ArrayList<AgentStateReadLogEntry>(current.size + page.size)
    out.addAll(current)
    for (entry in page) {
        if (seen.add(entry.id)) {
            out.add(entry)
        }
    }
    return out
}

/** Maps a failed list load's HTTP status: 403 hides the section; anything else shows retry. */
fun stateHistoryLoadFailure(httpCode: Int): StateHistoryLoadStatus =
    if (httpCode == 403) StateHistoryLoadStatus.Forbidden else StateHistoryLoadStatus.Failed

/** Maps a refused `POST /grants` error to a localized refusal kind, or null to show server text. */
fun stateGrantRefusalKind(
    httpCode: Int?,
    serverCode: String?,
): StateHistoryGrantRefusalKind? =
    when {
        serverCode == "state_history_grant_agent_not_found" -> StateHistoryGrantRefusalKind.NotGrantable
        serverCode == "state_history_grant_self" -> StateHistoryGrantRefusalKind.SelfPair
        httpCode == 403 || serverCode == "state_history_grant_forbidden" -> StateHistoryGrantRefusalKind.Forbidden
        else -> null
    }

/** Converts a roster [MemberProfile] into a [StateHistoryAgent], or null for non-agents. */
fun MemberProfile.toStateHistoryAgent(fallbackServerId: String? = null): StateHistoryAgent? {
    if (kind != MemberKind.Agent) return null
    val resolvedCreatorType =
        agentCreatorType?.takeIf { it.isNotBlank() }
            ?: if (!agentCreatorUserId.isNullOrBlank()) "user" else null
    val resolvedCreatorId =
        agentCreatorId?.takeIf { it.isNotBlank() }
            ?: agentCreatorUserId?.takeIf { it.isNotBlank() }
    return StateHistoryAgent(
        id = id.value,
        name = handle.ifBlank { displayName },
        displayName = displayName.takeIf { it.isNotBlank() },
        serverId = serverId?.value?.takeIf { it.isNotBlank() } ?: fallbackServerId,
        creatorType = resolvedCreatorType,
        creatorId = resolvedCreatorId,
        deletedAt = agentDeletedAt,
        inMemberLists = inMemberLists,
        assistantOwnerUserId = assistantOwnerUserId,
        managedByAppInstallId = managedByAppInstallId,
    )
}
