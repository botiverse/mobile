package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftAgentsApi
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.members.MembersAgentUsageInputs
import build.raft.app.members.MembersAgentsView
import build.raft.app.members.MembersListContent
import build.raft.app.members.MembersTab
import build.raft.app.members.RaftMembersPayload
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.raftEpochDayForDate

/**
 * Members › Agents › Usage fixtures shared by its UI and screenshot tests: a roster of four agents
 * (one on a Computer too old to report usage) and one `GET /agent-usage` answer for the 14 days
 * ending 2026-03-14 (today, partial at 12:00 UTC), as the server sends it.
 */
internal object MembersAgentUsageFixture {
    val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 3, 14),
            nowEpochMillis = 1_773_489_600_000L, // 2026-03-14T12:00:00Z
        )

    fun agent(id: String, name: String, creator: String? = null) =
        MemberProfile(
            id = MemberId(id),
            displayName = name,
            handle = name.lowercase(),
            kind = MemberKind.Agent,
            roleDescription = "claude",
            agentCreatorUserId = creator,
        )

    val roster =
        listOf(
            agent("agent-tenny", "Tenny", creator = "human-artea"),
            agent("agent-lagoon", "Lagoon"),
            agent("agent-volta", "Volta"),
            agent("agent-quarry", "Quarry"),
            MemberProfile(id = MemberId("human-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human, serverRole = "owner"),
        )

    // Day index 0 = 2026-03-01 .. 13 = 2026-03-14; tokens (new input, output) per agent per day.
    private val days = (1..14).map { "2026-03-${it.toString().padStart(2, '0')}" }
    private val daily =
        mapOf(
            "agent-tenny" to listOf(40, 52, 61, 0, 38, 70, 66, 90, 120, 84, 0, 140, 160, 60).map { it * 1_000L },
            "agent-lagoon" to listOf(30, 28, 26, 35, 22, 0, 18, 24, 20, 32, 26, 30, 22, 9).map { it * 1_000L },
            "agent-volta" to listOf(0, 0, 0, 0, 0, 0, 4, 6, 2, 0, 8, 5, 3, 1).map { it * 1_000L },
        )

    /** The answer; [agentIds] the agents the server answers for (the reader may inspect). */
    fun responseJson(
        from: String = "2026-03-01",
        to: String = "2026-03-14",
        agentIds: List<String> = listOf("agent-tenny", "agent-lagoon", "agent-volta", "agent-quarry"),
    ): String {
        val agents =
            agentIds.joinToString(",") { id ->
                if (id == "agent-quarry") {
                    """{"agent_id":"$id","since":null,"usage_reported":false,"computer_reports_usage":false,"runtime_reports_usage":true}"""
                } else {
                    """{"agent_id":"$id","since":"2026-03-01","usage_reported":true,"computer_reports_usage":true,"runtime_reports_usage":true}"""
                }
            }
        val rows =
            daily.filterKeys { it in agentIds }.flatMap { (id, values) ->
                values.mapIndexedNotNull { index, tokens ->
                    if (tokens == 0L) {
                        null
                    } else {
                        """{"day":"${days[index]}","agent_id":"$id","runtime":"claude","model":"claude-sonnet-4-6","input_new":${tokens * 3 / 4},"cache_read":${tokens * 4},"cache_write":0,"output":${tokens / 4},"reasoning_output":null,"turns":${tokens / 4_000 + 1}}"""
                    }
                }
            }.joinToString(",")
        val context =
            if ("agent-tenny" in agentIds) """{"agent_id":"agent-tenny","context_used":96000,"context_window":200000,"at":"2026-03-14T11:55:00Z"}""" else ""
        return """{"from":"$from","to":"$to","as_of":"2026-03-14T12:00:00Z","since":"2026-03-01","visible_agents":${agentIds.size},"agents":[$agents],"rows":[$rows],"context":[$context]}"""
    }

    /** The Members page on its Agents tab with the usage view wired to [api]. */
    @Composable
    fun Page(
        api: RaftAgentsApi,
        viewerRole: String? = "owner",
        initialAgentsView: MembersAgentsView = MembersAgentsView.Usage,
        onOpenAgentUsage: (MemberProfile) -> Unit = {},
        serverId: ServerId = ServerId("srv-1"),
        timeContext: RaftTimeContext = this.timeContext,
        nowMillisProvider: () -> Long = { 1_773_489_600_000L },
    ) {
        val payload = remember { RaftMembersPayload(instanceId = "members-usage-fixture", members = roster) }
        val client = remember(api) { RaftAgentsApiClient(api) }
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            PageContent(payload, client, viewerRole, initialAgentsView, onOpenAgentUsage, serverId, timeContext, nowMillisProvider)
        }
    }

    @Composable
    private fun PageContent(
        payload: RaftMembersPayload,
        client: RaftAgentsApiClient,
        viewerRole: String?,
        initialAgentsView: MembersAgentsView,
        onOpenAgentUsage: (MemberProfile) -> Unit,
        serverId: ServerId,
        timeContext: RaftTimeContext,
        nowMillisProvider: () -> Long,
    ) {
        MembersListContent(
            payload = payload,
            onAddHuman = {},
            onOpenMember = {},
            currentUserId = "human-artin",
            initialTab = MembersTab.Agents,
            initialAgentsView = initialAgentsView,
            agentUsage =
                MembersAgentUsageInputs(
                    agentsApiClient = client,
                    serverId = serverId,
                    viewerRole = viewerRole,
                    timeContext = timeContext,
                    onOpenAgentUsage = onOpenAgentUsage,
                    nowMillisProvider = nowMillisProvider,
                ),
        )
    }
}

/** `GET /agent-usage` answered by [responder]; every other call is unused. */
internal class FakeMembersAgentUsageApi(
    /** Runs before each answer: a test holds a read open with it. */
    private val gate: suspend () -> Unit = {},
    private val responder: (from: String, to: String) -> HomeNetworkResponse = { from, to ->
        HomeNetworkResponse(code = 200, bodyText = MembersAgentUsageFixture.responseJson(from, to))
    },
) : RaftAgentsApi {
    /** Each read: from, to, and the `agents=` filter (null for the whole list). */
    val requests = mutableListOf<Triple<String, String, MemberId?>>()

    /** The server of each read, in order. */
    val servers = mutableListOf<String>()

    override suspend fun agentUsage(serverId: ServerId, from: String, to: String, agentId: MemberId?): HomeNetworkResponse {
        requests += Triple(from, to, agentId)
        servers += serverId.value
        gate()
        return responder(from, to)
    }

    override suspend fun agents() = error("unused")
    override suspend fun agent(agentId: MemberId) = error("unused")
    override suspend fun createAgent(body: String) = error("unused")
    override suspend fun updateAgent(agentId: MemberId, body: String) = error("unused")
    override suspend fun startAgent(agentId: MemberId) = error("unused")
    override suspend fun stopAgent(agentId: MemberId) = error("unused")
    override suspend fun resetAgent(agentId: MemberId, body: String) = error("unused")
    override suspend fun deleteAgent(agentId: MemberId, body: String) = error("unused")
    override suspend fun assignMachine(agentId: MemberId, body: String) = error("unused")
    override suspend fun agentDirectMessages(agentId: MemberId) = error("unused")
    override suspend fun agentActivityLog(agentId: MemberId, limit: Int) = error("unused")
    override suspend fun agentWorkspaceFiles(agentId: MemberId, dirPath: String?) = error("unused")
    override suspend fun readAgentWorkspaceFile(agentId: MemberId, path: String) = error("unused")
    override suspend fun agentSkills(agentId: MemberId) = error("unused")
    override suspend fun agentExternalStatus(agentId: MemberId) = error("unused")
    override suspend fun agentScopes(agentId: MemberId) = error("unused")
    override suspend fun updateAgentScopes(agentId: MemberId, body: String) = error("unused")
    override suspend fun resetAgentScopes(agentId: MemberId) = error("unused")
    override suspend fun issueBootstrapToken(agentId: MemberId, body: String) = error("unused")
}
