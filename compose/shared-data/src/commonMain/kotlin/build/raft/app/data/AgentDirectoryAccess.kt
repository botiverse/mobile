package build.raft.app.data

/**
 * How much of an agent the viewer's Profile page reads from `GET /api/agents/:id/...`.
 *
 * botiverse/slock `routes/agents.ts`: a Guest of the server reads only `GET /agents` and
 * `GET /agents/:id` (the `channel_summary` public projection) plus View Context; every other
 * route under `/agents/:id/` is refused 403 [AGENT_DIRECTORY_GUEST_FORBIDDEN_CODE]. Web
 * AgentDetailPanel (`isBoundedPublicProjection`) then renders the public profile only and loads
 * none of the private sections, so the app does the same instead of asking and being refused.
 */
enum class AgentDetailReadScope {
    /** The summary and every private section (DMs, channels, reminders, activity log, skills, apps). */
    Full,

    /** `GET /agents/:id` only: name, avatar, status and the description the server lets through. */
    PublicProfile,
}

/** The server's refusal of a Guest on an agent route other than the public profile reads. */
const val AGENT_DIRECTORY_GUEST_FORBIDDEN_CODE: String = "agent_directory_guest_forbidden"

/** True when [serverRole] (the viewer's role on the current server) is a Guest's. */
fun isGuestServerRole(serverRole: String?): Boolean =
    serverRole?.trim()?.equals("guest", ignoreCase = true) == true

/** The read a viewer with [serverRole] may make of an agent of that server. An unknown role reads [AgentDetailReadScope.Full]. */
fun agentDetailReadScopeFor(serverRole: String?): AgentDetailReadScope =
    if (isGuestServerRole(serverRole)) AgentDetailReadScope.PublicProfile else AgentDetailReadScope.Full

/** `profileProjection == "channel_summary"`: the server answered with the bounded public profile. */
fun isChannelSummaryProjection(profileProjection: String?): Boolean =
    profileProjection?.trim()?.equals("channel_summary", ignoreCase = true) == true
