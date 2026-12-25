package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * How much of an agent the viewer's Profile page reads from `GET /api/agents/:id/...`.
 *
 * botiverse/slock `routes/agents.ts` + `lib/actorPermissions.ts`:
 * - A Guest reads only `GET /agents` and `GET /agents/:id` (the `channel_summary` public
 *   projection) plus View Context; every other route under `/agents/:id/` is refused 403
 *   [AGENT_DIRECTORY_GUEST_FORBIDDEN_CODE].
 * - Private agent surfaces (`channels`, `agent-dms`, `activity-log`, `skills`, `reminders`,
 *   `external-status`) require `canInspectAgentPrivateSurfaces`: server `owner` / `admin`
 *   (`editAgents`), or the agent's human creator (`creatorType == "user" && creatorId == userId`).
 *   A plain `member` opening an agent someone else created receives 403 `insufficient_role` on all
 *   of them, so non-`owner`/non-`admin` viewers read `GET /agents/:id` first and only fetch private
 *   sections when the summary proves creator authority (fail-closed when creator is unknown).
 */
enum class AgentDetailReadScope {
    /**
     * Viewer holds `editAgents` (`owner` / `admin`): read the summary and every private section
     * (DMs, channels, reminders, activity log, skills, external status, apps) in parallel.
     */
    Full,

    /**
     * Non-`owner`/non-`admin` member or unknown role: read `GET /agents/:id` first and ask for
     * private sections only when the summary proves human creator authority (fail-closed).
     */
    PrivateIfCreator,

    /** `GET /agents/:id` only: name, avatar, status and the description the server lets through. */
    PublicProfile,
}

/** The server's refusal of a Guest on an agent route other than the public profile reads. */
const val AGENT_DIRECTORY_GUEST_FORBIDDEN_CODE: String = "agent_directory_guest_forbidden"

/**
 * The read a viewer with [serverRole] may make of an agent of that server:
 * - `guest` -> [AgentDetailReadScope.PublicProfile].
 * - `owner` / `admin` (`editAgents`) -> [AgentDetailReadScope.Full].
 * - `member` or unknown/blank role -> [AgentDetailReadScope.PrivateIfCreator] (fail-closed).
 */
fun agentDetailReadScopeFor(serverRole: String?): AgentDetailReadScope =
    when {
        isGuestServerRole(serverRole) -> AgentDetailReadScope.PublicProfile
        serverRoleCanEditAgents(serverRole) -> AgentDetailReadScope.Full
        else -> AgentDetailReadScope.PrivateIfCreator
    }

/**
 * Mirrors `botiverse/slock` `packages/server/src/lib/actorPermissions.ts`
 * (`roleCanInspectAgentPrivateSurfaces` / `decideAgentResourceAuthority`) plus the Guest router
 * guard (`routes/agents.ts`): only server `owner`/`admin` (`editAgents`) or the agent's human
 * creator (`creatorType == "user" && creatorId == currentUserId`) may read private agent surfaces.
 *
 * Fail-closed: a Guest, a bounded `channel_summary` projection, a blank/null viewer id, or an
 * unknown/non-user creator returns `false`.
 */
@RaftCoreInternalApi fun canInspectAgentPrivateSurfaces(
    serverRole: String?,
    currentUserId: String?,
    creatorType: String?,
    creatorId: String?,
    profileProjection: String? = null,
): Boolean {
    if (isGuestServerRole(serverRole) || isChannelSummaryProjection(profileProjection)) return false
    if (serverRoleCanEditAgents(serverRole)) return true
    val cleanUserId = currentUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val cleanCreatorType = creatorType?.trim()?.lowercase()
    val cleanCreatorId = creatorId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return cleanCreatorType == "user" && cleanCreatorId == cleanUserId
}

/** `profileProjection == "channel_summary"`: the server answered with the bounded public profile. */
fun isChannelSummaryProjection(profileProjection: String?): Boolean =
    profileProjection?.trim()?.equals("channel_summary", ignoreCase = true) == true
