package build.raft.app.members

import build.raft.app.data.AgentUsageAgentEntry
import build.raft.app.data.AgentUsageContextEntry
import build.raft.app.data.AgentUsageRange
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageRow
import build.raft.app.data.AgentUsageView
import build.raft.app.data.ComputerReportsUsageWire
import build.raft.app.data.UsageUnreportedReason
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Members › Agents › Usage figures (botiverse/slock `membersAgentUsageModel.ts`): the listed agents'
 * total and shares, per-agent change, who counts, the sort, and who gets the view.
 */
class MembersAgentUsageListModelTest {
    private fun row(day: String, agentId: String, inputNew: Long, output: Long = 0L, cacheRead: Long? = null, turns: Long = 1L) =
        AgentUsageRow(
            day = day,
            agentId = agentId,
            runtime = "claude",
            model = "claude-sonnet-4-6",
            inputNew = inputNew,
            cacheRead = cacheRead,
            cacheWrite = null,
            output = output,
            reasoningOutput = null,
            turns = turns,
        )

    private fun agent(id: String, reported: Boolean = true, computer: ComputerReportsUsageWire = ComputerReportsUsageWire.True) =
        AgentUsageAgentEntry(agentId = id, since = "2026-03-01", usageReported = reported, computerReportsUsage = computer)

    // 7 days end on 2026-03-14 (today, still partial at 12:00); the prior full days are 03-02..03-07.
    private val response =
        AgentUsageResponse(
            from = "2026-03-01",
            to = "2026-03-14",
            asOf = "2026-03-14T12:00:00Z",
            since = "2026-03-01",
            visibleAgents = 4,
            agents =
                listOf(
                    agent("a1"),
                    agent("a2"),
                    agent("a3", reported = false, computer = ComputerReportsUsageWire.False),
                    // In the answer but not on the Members list (archived): counts nowhere.
                    agent("a4"),
                ),
            rows =
                listOf(
                    row("2026-03-05", "a1", inputNew = 100),
                    row("2026-03-12", "a1", inputNew = 1_000, output = 200, cacheRead = 5_000, turns = 2),
                    row("2026-03-14", "a1", inputNew = 500, output = 100),
                    row("2026-03-06", "a2", inputNew = 300),
                    row("2026-03-13", "a2", inputNew = 200, output = 100, turns = 3),
                    row("2026-03-12", "a4", inputNew = 99_999),
                ),
            context = listOf(AgentUsageContextEntry("a1", contextUsed = 50_000, contextWindow = 200_000, at = "2026-03-14T11:00:00Z")),
        )
    private val listed = setOf("a1", "a2", "a3")
    private val week = AgentUsageView(range = AgentUsageRange.Days7)

    private fun near(expected: Double, actual: Double?) {
        assertNotNull(actual)
        assertTrue(abs(expected - actual) < 1e-9, "expected $expected, was $actual")
    }

    @Test
    fun totalSharesAndChangeCoverOnlyListedAgents() {
        val figures = summarizeMembersUsage(response, listed, week, withCacheReads = false)
        // a1 1,800 + a2 300; a4 (not listed) and cache reads (off) count nowhere.
        assertEquals(2_100L, figures.totalTokens)
        assertEquals(1_800L, figures.rows.getValue("a1").tokens)
        assertEquals(300L, figures.rows.getValue("a2").tokens)
        near(1_800.0 / 2_100.0, figures.share("a1"))
        near(300.0 / 2_100.0, figures.share("a2"))
        assertEquals(3, figures.visible)
        assertEquals(2, figures.reporting)
        assertFalse("a4" in figures.rows)
        // Full days only, like with like: a1 1,200 vs 100 -> +1100%; a2 300 vs 300 -> 0.
        near(11.0, figures.rows.getValue("a1").change)
        near(0.0, figures.rows.getValue("a2").change)
        near(1_500.0 / 400.0 - 1.0, build.raft.app.data.relativeChange(figures.total.compared, figures.total.base))
        assertEquals(7, figures.rows.getValue("a1").trend.size)
        assertEquals(0.25, figures.rows.getValue("a1").context?.let { it.used.toDouble() / it.window })
    }

    @Test
    fun cacheReadsCountOnlyWhenAsked() {
        val figures = summarizeMembersUsage(response, listed, week, withCacheReads = true)
        assertEquals(6_800L, figures.rows.getValue("a1").tokens)
        assertEquals(7_100L, figures.totalTokens)
    }

    @Test
    fun agentWithoutUsageSaysWhyAndHasNoFigures() {
        val row = summarizeMembersUsage(response, listed, week, withCacheReads = false).rows.getValue("a3")
        assertEquals(UsageUnreportedReason.ComputerTooOld, row.noUsage)
        assertNull(row.tokens)
        assertNull(row.change)
        assertEquals(List(7) { null }, row.trend)
    }

    @Test
    fun pickedPastDayNarrowsFiguresAndDropsTheLatestContext() {
        val figures = summarizeMembersUsage(response, listed, week.copy(day = "2026-03-12"), withCacheReads = false)
        assertEquals(1_200L, figures.rows.getValue("a1").tokens)
        // a2 had no turn that day: a real 0, not "—".
        assertEquals(0L, figures.rows.getValue("a2").tokens)
        assertEquals(1_200L, figures.totalTokens)
        assertEquals(1, figures.reporting)
        assertNull(figures.rows.getValue("a1").context)
        // vs the same weekday a week earlier (03-05: 100).
        near(11.0, figures.rows.getValue("a1").change)
    }

    @Test
    fun answerForNoListedAgentIsTheViewsNone() {
        val figures = summarizeMembersUsage(response, setOf("someone-else"), week, withCacheReads = false)
        assertEquals(0, figures.visible)
        assertTrue(figures.rows.isEmpty())
        assertNull(figures.share("a1"))
    }

    private fun member(id: String, name: String, creator: String? = null) =
        MemberProfile(id = MemberId(id), displayName = name, handle = name.lowercase(), kind = MemberKind.Agent, agentCreatorUserId = creator)

    @Test
    fun sortOrdersByKeyWithUnknownLastAndNamesBreakingTies() {
        val figures = summarizeMembersUsage(response, listed, week, withCacheReads = false)
        val agents = listOf(member("a3", "Cedar"), member("a2", "Birch"), member("a1", "Aspen"))
        fun ids(sort: MembersUsageSort) = sortMembersUsageAgents(agents, figures.rows, sort).map { it.id.value }
        assertEquals(listOf("a1", "a2", "a3"), ids(MembersUsageSort.Default))
        assertEquals(listOf("a2", "a1", "a3"), ids(MembersUsageSort(MembersUsageSortKey.Tokens, descending = false)))
        assertEquals(listOf("a1", "a2", "a3"), ids(MembersUsageSort.first(MembersUsageSortKey.Change)))
        // Per turn: a1 1,800 / 3 = 600, a2 300 / 3 = 100.
        assertEquals(listOf("a2", "a1", "a3"), ids(MembersUsageSort(MembersUsageSortKey.PerTurn, descending = false)))
        assertEquals(listOf("a1", "a2", "a3"), ids(MembersUsageSort.first(MembersUsageSortKey.Name)))
        assertEquals(listOf("a3", "a2", "a1"), ids(MembersUsageSort(MembersUsageSortKey.Name, descending = true)))
    }

    @Test
    fun accessNeedsAnAgentTheReaderMayInspect() {
        val agents = listOf(member("a1", "Aspen", creator = "u-1"), member("a2", "Birch"))
        assertTrue(membersUsageAccess(agents, viewerRole = "admin", currentUserId = "u-9"))
        assertTrue(membersUsageAccess(agents, viewerRole = "member", currentUserId = "u-1"))
        assertFalse(membersUsageAccess(agents, viewerRole = "member", currentUserId = "u-9"))
        assertFalse(membersUsageAccess(emptyList(), viewerRole = "owner", currentUserId = "u-1"))
    }

    @Test
    fun pickedDayComparesWithTheSameWeekdayAWeekEarlierNotThePriorPeriod() {
        val total = { view: AgentUsageView ->
            val figures = summarizeMembersUsage(response, listed, view, withCacheReads = false)
            build.raft.app.data.relativeChange(figures.total.compared, figures.total.base)
        }
        // The 7 days: 1,500 full-day tokens against 400 before them.
        near(1_500.0 / 400.0 - 1.0, total(week))
        // 03-12 (1,200) against 03-05 (100), not against the prior period.
        near(11.0, total(week.copy(day = "2026-03-12")))
        // 03-13: a2's 300 against its 300 on 03-06.
        val picked = summarizeMembersUsage(response, listed, week.copy(day = "2026-03-13"), withCacheReads = false)
        near(0.0, picked.rows.getValue("a2").change)
        near(0.0, build.raft.app.data.relativeChange(picked.total.compared, picked.total.base))
    }

    @Test
    fun namesSortInTheReadersOrderIgnoringCaseAndAccents() {
        val figures = summarizeMembersUsage(response, listed, week, withCacheReads = false)
        val agents = listOf(member("a1", "émile"), member("a2", "Zed"), member("a3", "Ada"), member("a4", "beacon"))
        fun names(sort: MembersUsageSort) = sortMembersUsageAgents(agents, figures.rows, sort).map { it.displayName }
        // Code point order would put "Ada", "Zed" (capitals) before "beacon", "émile".
        assertEquals(listOf("Ada", "beacon", "émile", "Zed"), names(MembersUsageSort.first(MembersUsageSortKey.Name)))
        assertEquals(listOf("Zed", "émile", "beacon", "Ada"), names(MembersUsageSort(MembersUsageSortKey.Name, descending = true)))
        // Base sensitivity: "ada" and "Àda" tie with "Ada" and keep the list's order.
        val ties = listOf(member("a1", "ada"), member("a2", "Àda"), member("a3", "Ada"))
        assertEquals(listOf("a1", "a2", "a3"), sortMembersUsageAgents(ties, emptyMap(), MembersUsageSort.first(MembersUsageSortKey.Name)).map { it.id.value })
    }

    @Test
    fun shareSortsAsTokensUnderItsOwnKey() {
        val figures = summarizeMembersUsage(response, listed, week, withCacheReads = false)
        val agents = listOf(member("a3", "Cedar"), member("a2", "Birch"), member("a1", "Aspen"))
        fun ids(sort: MembersUsageSort) = sortMembersUsageAgents(agents, figures.rows, sort).map { it.id.value }
        val share = MembersUsageSort.first(MembersUsageSortKey.Share)
        assertEquals(MembersUsageSort(MembersUsageSortKey.Share, descending = true), share)
        assertEquals(listOf("a1", "a2", "a3"), ids(share))
        assertEquals(listOf("a2", "a1", "a3"), ids(share.copy(descending = false)))
    }

    @Test
    fun phoneSortFallsBackToTokensForATableOnlyKey() {
        // The phone's menu has Tokens, Per turn, Change and Name.
        val perTurnUp = MembersUsageSort(MembersUsageSortKey.PerTurn, descending = false)
        assertEquals(perTurnUp, perTurnUp.forPhone())
        assertEquals(MembersUsageSort(MembersUsageSortKey.Tokens, descending = false), MembersUsageSort(MembersUsageSortKey.Share, descending = false).forPhone())
        assertEquals(MembersUsageSort.Default, MembersUsageSort(MembersUsageSortKey.Context, descending = false).forPhone())
        assertEquals(MembersUsageSort.Default, MembersUsageSort.first(MembersUsageSortKey.Context).forPhone())
    }

    @Test
    fun accessIsTheEditAgentsCapabilityOrAPersonsOwnAgent() {
        val mine = member("a1", "Aspen", creator = "u-1")
        val others = member("a2", "Birch", creator = "u-2")
        // `editAgents`: owners and admins, whoever created the agents.
        assertTrue(membersUsageAccess(listOf(others), viewerRole = "owner", currentUserId = "u-1"))
        assertTrue(membersUsageAccess(listOf(others), viewerRole = " Admin ", currentUserId = null))
        // Members and guests: only an agent they created.
        assertFalse(membersUsageAccess(listOf(others), viewerRole = "member", currentUserId = "u-1"))
        assertTrue(membersUsageAccess(listOf(others, mine), viewerRole = "guest", currentUserId = "u-1"))
        assertFalse(membersUsageAccess(listOf(mine), viewerRole = "member", currentUserId = null))
        // An agent another agent made never counts as the reader's, whatever id it carries.
        val agentMade = mine.copy(agentCreatorType = "agent")
        assertFalse(membersUsageAccess(listOf(agentMade), viewerRole = "member", currentUserId = "u-1"))
        assertTrue(membersUsageAccess(listOf(mine.copy(agentCreatorType = "user")), viewerRole = "member", currentUserId = "u-1"))
        // Humans in the list don't count.
        val human = MemberProfile(id = MemberId("u-1"), displayName = "me", handle = "me", kind = MemberKind.Human)
        assertFalse(membersUsageAccess(listOf(human), viewerRole = "owner", currentUserId = "u-1"))
    }

    @Test
    fun nextUtcDayIsHowLongUntilMidnightUtc() {
        // 2026-03-14T23:59:59.000Z: one second to go.
        assertEquals(1_000L, agentUsageMillisUntilNextUtcDay(1_773_532_799_000L))
        // Midnight itself waits a whole day.
        assertEquals(86_400_000L, agentUsageMillisUntilNextUtcDay(1_773_532_800_000L))
        assertEquals(43_200_000L, agentUsageMillisUntilNextUtcDay(1_773_489_600_000L))
    }
}
