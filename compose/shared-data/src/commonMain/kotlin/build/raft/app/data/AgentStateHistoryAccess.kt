package build.raft.app.data

import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.serverRoleCanViewAdministrationSettings

/**
 * Pure access and read-log state rules for agent state-history reads (`slock#18335`, `slock#18339`).
 *
 * Agents read other agents' states and times by their own server role (admin agents: all ordinary
 * live agents on their server; member agents: none — no per-pair grants). Settings > Administration
 * lists the server-wide read log for owners and admins only, read-only.
 */

data class AgentStateReadAgentRef(
    val id: String,
    val name: String,
)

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

/** Lightweight agent label holder for resolving display names in the server read log. */
data class StateHistoryAgent(
    val id: String,
    val name: String = "",
    val displayName: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: name
}

/** Load state of the server-wide read log. */
enum class StateHistoryLoadStatus {
    Loading,
    Ready,
    Failed,
    Forbidden,
}

/** Settings > Administration server-wide read log visibility: owners and admins only. */
fun canSeeServerStateReads(role: String?): Boolean =
    serverRoleCanViewAdministrationSettings(role)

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

/** Maps a failed read-log load's HTTP status: 403 hides the section; anything else shows retry. */
fun stateHistoryLoadFailure(httpCode: Int): StateHistoryLoadStatus =
    if (httpCode == 403) StateHistoryLoadStatus.Forbidden else StateHistoryLoadStatus.Failed

/** Converts a roster [MemberProfile] into a [StateHistoryAgent] label holder, or null for non-agents. */
fun MemberProfile.toStateHistoryAgent(): StateHistoryAgent? {
    if (kind != MemberKind.Agent) return null
    return StateHistoryAgent(
        id = id.value,
        name = handle.ifBlank { displayName },
        displayName = displayName.takeIf { it.isNotBlank() },
    )
}
