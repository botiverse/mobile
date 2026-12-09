package build.raft.app.members

import build.raft.app.data.AgentUsageContextReading
import build.raft.app.data.AgentUsageFigures
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageRow
import build.raft.app.data.AgentUsageView
import build.raft.app.data.UsageUnreportedReason
import build.raft.app.data.chartAgentUsageTokens
import build.raft.app.data.relativeChange
import build.raft.app.data.summarizeUsageRows
import build.raft.app.data.tokensPerTurn
import build.raft.app.data.usageContext
import build.raft.app.data.usageReported
import build.raft.app.data.usageSince
import build.raft.app.data.usageUnreportedReason
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile

// The figures of Members › Agents › Usage (botiverse/slock `membersAgentUsageModel.ts`,
// #proj-o11y:#36 step 2): one answer of `GET /api/servers/:serverId/agent-usage` (no `agents=`)
// for every agent the reader may inspect, summed for the whole list and per agent with the
// per-agent Usage tab's own math (AgentUsage.kt), and the list's sort. Pure: no Compose.

/** The Agents tab's two views (web `AgentsListView`). */
internal enum class MembersAgentsView { Details, Usage }

/** One agent's row of the usage view; a null figure reads "—" (not reported, or before its data starts). */
internal data class MembersUsageRow(
    /** Not null: no turn of the agent has reported usage yet, and why. Every figure is null then. */
    val noUsage: UsageUnreportedReason?,
    /** New input + cache write + output, plus cache reads when asked. */
    val tokens: Long?,
    val perTurn: Double?,
    /** The latest context reading; null for a past day (it is the latest only) or when not reported. */
    val context: AgentUsageContextReading?,
    /** Against the prior period of the same length, or a picked day against the same weekday a week earlier. */
    val change: Double?,
    /** The range's days, oldest first, for the trend line: null before the data starts. */
    val trend: List<Long?>,
)

internal data class MembersUsageFigures(
    /** The listed agents together, from the earliest of their `since`. */
    val total: AgentUsageFigures,
    /** The total's tokens, as the rows count them: what Share divides by. */
    val totalTokens: Long?,
    /** Listed agents with usage in the shown period. */
    val reporting: Int,
    /** Listed agents the reader may inspect (the answer's agents in the list). */
    val visible: Int,
    val rows: Map<String, MembersUsageRow>,
) {
    /** The agent's share of all listed agents' tokens; null when either is unknown or the total is 0. */
    fun share(agentId: String): Double? {
        val tokens = rows[agentId]?.tokens ?: return null
        val total = totalTokens?.takeIf { it > 0L } ?: return null
        return tokens.toDouble() / total.toDouble()
    }
}

/**
 * The usage view's figures over the agents the list shows ([listed]): the answer may hold others
 * the reader may inspect (an archived agent, one the Members list leaves out), which count nowhere.
 * The total starts at the earliest `since` of the listed agents (never before the server's), so
 * days before any of them reported read "—" and the change compares like with like.
 */
internal fun summarizeMembersUsage(
    response: AgentUsageResponse,
    listed: Set<String>,
    view: AgentUsageView,
    withCacheReads: Boolean,
): MembersUsageFigures {
    val agents = response.agents.filter { it.agentId in listed }
    val answered = agents.map { it.agentId }.toSet()
    val groupRows = response.rows.filter { it.agentId in answered }
    val earliestAgentSince = agents.mapNotNull { it.since }.minOrNull()
    val since = listOfNotNull(response.since, earliestAgentSince).maxOrNull()
    val total = summarizeUsageRows(response, groupRows, since, view, withCacheReads)
    val shownDays = view.day?.let { setOf(it) } ?: total.days.map { it.day }.toSet()
    val rowsByAgent = LinkedHashMap<String, MutableList<AgentUsageRow>>()
    agents.forEach { rowsByAgent[it.agentId] = mutableListOf() }
    response.rows.forEach { row -> rowsByAgent[row.agentId]?.add(row) }
    // The context is the latest reading only: not shown for a past day.
    val pickedPast = view.day != null && view.day != response.to

    val rows = LinkedHashMap<String, MembersUsageRow>()
    for (agent in agents) {
        val agentId = agent.agentId
        if (!usageReported(response, agentId)) {
            rows[agentId] =
                MembersUsageRow(
                    noUsage = usageUnreportedReason(response, agentId),
                    tokens = null,
                    perTurn = null,
                    context = null,
                    change = null,
                    trend = total.days.map { null },
                )
            continue
        }
        val figures = summarizeUsageRows(response, rowsByAgent[agentId].orEmpty(), usageSince(response, agentId), view, withCacheReads)
        rows[agentId] =
            MembersUsageRow(
                noUsage = null,
                tokens = if (figures.noData) null else chartAgentUsageTokens(figures.sums, withCacheReads),
                perTurn = if (figures.noData) null else tokensPerTurn(figures.sums),
                context = if (pickedPast) null else usageContext(response, agentId),
                change = if (figures.noData) null else relativeChange(figures.compared, figures.base),
                trend = figures.days.map { day -> if (day.noData) null else chartAgentUsageTokens(day.sums, withCacheReads) ?: 0L },
            )
    }
    return MembersUsageFigures(
        total = total,
        totalTokens = if (total.noData) null else chartAgentUsageTokens(total.sums, withCacheReads),
        reporting = groupRows.filter { it.day in shownDays }.map { it.agentId }.toSet().size,
        visible = agents.size,
        rows = rows,
    )
}

/** What the list sorts by. Share orders as Tokens (it is tokens over one total), so it is no key. */
internal enum class MembersUsageSortKey { Tokens, PerTurn, Change, Context, Name }

/** The keys the phone's Sort menu offers, in its order (#proj-o11y:#63, the web's narrow layout). */
internal val MembersUsageMenuSortKeys: List<MembersUsageSortKey> =
    listOf(MembersUsageSortKey.Tokens, MembersUsageSortKey.PerTurn, MembersUsageSortKey.Change, MembersUsageSortKey.Name)

internal data class MembersUsageSort(
    val key: MembersUsageSortKey = MembersUsageSortKey.Tokens,
    /** Numbers: highest first. Name: Z to A. */
    val descending: Boolean = true,
) {
    companion object {
        val Default = MembersUsageSort()

        /** A key's first order: names A to Z, numbers highest first (web `firstUsageSort`). */
        fun first(key: MembersUsageSortKey): MembersUsageSort =
            MembersUsageSort(key = key, descending = key != MembersUsageSortKey.Name)
    }
}

private fun MembersUsageRow?.sortValue(key: MembersUsageSortKey): Double? {
    if (this == null) return null
    return when (key) {
        MembersUsageSortKey.Tokens -> tokens?.toDouble()
        MembersUsageSortKey.PerTurn -> perTurn
        MembersUsageSortKey.Change -> change
        MembersUsageSortKey.Context -> context?.let { it.used.toDouble() / it.window.toDouble() }
        MembersUsageSortKey.Name -> null
    }
}

private fun MemberProfile.usageSortName(): String = displayName.ifBlank { handle }.lowercase()

/**
 * The agents in the sort's order (web `sortUsageEntries`). What is not known ("—") goes last
 * either way; ties keep their name order.
 */
internal fun sortMembersUsageAgents(
    agents: List<MemberProfile>,
    rows: Map<String, MembersUsageRow>,
    sort: MembersUsageSort,
): List<MemberProfile> {
    val byName = compareBy<MemberProfile> { it.usageSortName() }
    if (sort.key == MembersUsageSortKey.Name) {
        return if (sort.descending) agents.sortedWith(byName.reversed()) else agents.sortedWith(byName)
    }
    val sign = if (sort.descending) -1 else 1
    return agents.sortedWith { a, b ->
        val x = rows[a.id.value].sortValue(sort.key)
        val y = rows[b.id.value].sortValue(sort.key)
        when {
            x == null && y == null -> byName.compare(a, b)
            x == null -> 1
            y == null -> -1
            x == y -> byName.compare(a, b)
            else -> sign * x.compareTo(y)
        }
    }
}

/**
 * Web `useMembersUsageAccess`: the reader gets the usage view when they may inspect at least one
 * listed agent (`canViewAgentPrivateSurfaces`: `editAgents`, an owner or admin, or the agent's
 * human creator). The server answers for exactly those.
 */
internal fun membersUsageAccess(
    agents: List<MemberProfile>,
    viewerRole: String?,
    currentUserId: String?,
): Boolean {
    val listed = agents.filter { it.kind == MemberKind.Agent }
    if (listed.isEmpty()) return false
    val role = viewerRole?.trim()?.lowercase()
    if (role == "owner" || role == "admin") return true
    val userId = currentUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return listed.any { it.agentCreatorUserId?.trim() == userId }
}
