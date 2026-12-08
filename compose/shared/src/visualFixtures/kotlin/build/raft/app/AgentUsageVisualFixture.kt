package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.base.BasePager
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.compat.pager.Page
import build.raft.app.data.AgentUsageAgentEntry
import build.raft.app.data.AgentUsageContextEntry
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageRow
import build.raft.app.data.AgentUsageView
import build.raft.app.data.agentUsageAddDays
import build.raft.app.data.agentUsageRequestWindow
import build.raft.app.data.agentUsageUtcDay
import build.raft.app.members.AgentUsageLoadState
import build.raft.app.members.MembersAgentUsageTabBody
import build.raft.app.model.RaftTimeContext

const val AGENT_USAGE_VISUAL_PAGE = "compose_members_agent_usage_visual"

/** Which fixture agent the case draws: `codex` (default) or `mixed`. */
const val AGENT_USAGE_VISUAL_AGENT = "agent"

/**
 * The Agent page's Usage tab over the web case's own fixture (slock
 * packages/web/visual-testing/agent-usage/agentUsageFixture.ts, drawn by AgentUsageTabCases.tsx as
 * components.members.agent-detail.usage / .usage.mixed): three agents over 30 UTC days counted back
 * from today. Today is the capture's pinned clock ([VisualFixtureData.Locale.NOW_EPOCH_MILLIS], the
 * web's fixtureData.locale.nowEpochMillis) and the as-of is 11:00 UTC that day, as on the web.
 * Default view (last 7 days, cache reads off). No network.
 */
@Page(AGENT_USAGE_VISUAL_PAGE, supportInLocal = true)
internal class AgentUsageVisualPage : BasePager() {
    override fun willInit() {
        super.willInit()
        val agentId =
            when (pageData.params.optString(AGENT_USAGE_VISUAL_AGENT)) {
                "mixed" -> "usage-agent-mixed"
                "claude" -> "usage-agent-claude"
                else -> "usage-agent-codex"
            }
        setContent { AgentUsageVisualContent(agentId) }
    }
}

@Composable
private fun AgentUsageVisualContent(agentId: String) {
    val nowMillis = VisualFixtureData.Locale.NOW_EPOCH_MILLIS
    val today = agentUsageUtcDay(nowMillis)
    val timeContext =
        remember {
            RaftTimeContext(
                localOffsetMinutes = VisualFixtureData.Locale.UTC_OFFSET_MINUTES,
                todayEpochDay = VisualFixtureData.Locale.TODAY_EPOCH_DAY.toLong(),
                nowEpochMillis = nowMillis,
            )
        }
    var view by remember { mutableStateOf(AgentUsageView()) }
    var withCacheReads by remember { mutableStateOf(false) }
    val window = agentUsageRequestWindow(view.range.days, today)
    val response = remember(window) { visualAgentUsageResponse(agentId, window.from, window.to, today) }
    // MembersAgentUsageTab draws its body inside the design-system theme too.
    RaftDesignSystemTheme {
        MembersAgentUsageTabBody(
            agentId = agentId,
            loadState = AgentUsageLoadState.Ready(response),
            view = view,
            withCacheReads = withCacheReads,
            fallbackToday = today,
            timeContext = timeContext,
            onViewChange = { view = it },
            onWithCacheReadsChange = { withCacheReads = it },
            onRetry = {},
            onOpenComputer = null,
        )
    }
}

/** What `GET /api/servers/:serverId/agent-usage` answers for one agent (web `agentUsageFixtureResponse`). */
private fun visualAgentUsageResponse(agentId: String, from: String, to: String, today: String): AgentUsageResponse {
    val asOf = "${today}T11:00:00.000Z"
    val agentRows =
        VisualUsageRows
            .filter { it.agentId == agentId }
            .map { row ->
                AgentUsageRow(
                    day = agentUsageAddDays(today, -row.daysAgo),
                    agentId = row.agentId,
                    runtime = row.runtime,
                    model = row.model,
                    inputNew = row.inputNew,
                    cacheRead = row.cacheRead,
                    cacheWrite = row.cacheWrite,
                    output = row.output,
                    reasoningOutput = row.reasoning,
                    turns = row.turns,
                )
            }
    val firstDay = agentRows.minOfOrNull { it.day }
    val context = VisualUsageContext[agentId]
    return AgentUsageResponse(
        from = from,
        to = to,
        asOf = asOf,
        since = agentUsageAddDays(today, -29),
        visibleAgents = 1,
        agents = listOf(AgentUsageAgentEntry(agentId = agentId, since = firstDay, usageReported = firstDay != null)),
        rows = agentRows.filter { it.day in from..to },
        context =
            if (context == null) {
                emptyList()
            } else {
                listOf(AgentUsageContextEntry(agentId = agentId, contextUsed = context.first, contextWindow = context.second, at = asOf))
            },
    )
}

private class VisualUsageRow(
    val agentId: String,
    val daysAgo: Int,
    val runtime: String,
    val model: String,
    val inputNew: Long?,
    val cacheRead: Long?,
    val cacheWrite: Long?,
    val output: Long?,
    val reasoning: Long?,
    val turns: Long,
)

/** The latest context reading per agent: only the Codex agent reports a window. */
private val VisualUsageContext: Map<String, Pair<Long?, Long?>> =
    mapOf(
        "usage-agent-codex" to (182_400L to 258_400L),
        "usage-agent-mixed" to (null to null),
        "usage-agent-claude" to (null to null),
    )

/** agentUsageFixture.ts ROWS, in order: agent, days ago, runtime, model, input new, cache read, cache write, output, reasoning, turns. */
private val VisualUsageRows: List<VisualUsageRow> =
    listOf(
        VisualUsageRow("usage-agent-claude", 29, "claude", "opus", 4344L, 1119762703L, 3096509L, 562386L, null, 531L),
        VisualUsageRow("usage-agent-claude", 28, "claude", "opus", 3946L, 1102974810L, 2647061L, 518956L, null, 471L),
        VisualUsageRow("usage-agent-claude", 27, "claude", "opus", 3438L, 773108924L, 2112844L, 458593L, null, 452L),
        VisualUsageRow("usage-agent-claude", 26, "claude", "opus", 1596L, 420400955L, 3018174L, 250930L, null, 190L),
        VisualUsageRow("usage-agent-claude", 25, "claude", "opus", 5726L, 1382097147L, 2521135L, 836287L, null, 689L),
        VisualUsageRow("usage-agent-claude", 24, "claude", "opus", 5308L, 1461312173L, 2311613L, 833376L, null, 606L),
        VisualUsageRow("usage-agent-claude", 23, "claude", "opus", 7398L, 1803745508L, 3324148L, 1087110L, null, 952L),
        VisualUsageRow("usage-agent-claude", 22, "claude", "opus", 10926L, 2916584327L, 4861590L, 1711318L, null, 1306L),
        VisualUsageRow("usage-agent-claude", 21, "claude", "opus", 4448L, 1112342539L, 1705562L, 631170L, null, 542L),
        VisualUsageRow("usage-agent-claude", 20, "claude", "opus", 6812L, 1884541277L, 5114601L, 1126897L, null, 872L),
        VisualUsageRow("usage-agent-claude", 19, "claude", "opus", 4842L, 1298869405L, 2035213L, 685124L, null, 736L),
        VisualUsageRow("usage-agent-claude", 18, "claude", "opus", 1896L, 315285624L, 907655L, 290810L, null, 251L),
        VisualUsageRow("usage-agent-claude", 17, "claude", "opus", 7328L, 1744801320L, 3755430L, 1191676L, null, 833L),
        VisualUsageRow("usage-agent-claude", 16, "claude", "opus", 9386L, 1931236201L, 3831050L, 1211047L, null, 1214L),
        VisualUsageRow("usage-agent-claude", 15, "claude", "opus", 11136L, 2221312265L, 3947314L, 1355488L, null, 1311L),
        VisualUsageRow("usage-agent-claude", 14, "claude", "opus", 9798L, 1855966768L, 4091636L, 1214789L, null, 1107L),
        VisualUsageRow("usage-agent-claude", 13, "claude", "opus", 8252L, 1572870294L, 2930635L, 998879L, null, 1004L),
        VisualUsageRow("usage-agent-claude", 12, "claude", "opus", 6220L, 1188913210L, 3711987L, 682069L, null, 877L),
        VisualUsageRow("usage-agent-claude", 11, "claude", "opus", 7368L, 1327431567L, 2616018L, 753772L, null, 1051L),
        VisualUsageRow("usage-agent-claude", 10, "claude", "opus", 7564L, 1490646789L, 3436145L, 1067675L, null, 807L),
        VisualUsageRow("usage-agent-claude", 9, "claude", "opus", 7660L, 1665716824L, 3573363L, 1117949L, null, 730L),
        VisualUsageRow("usage-agent-claude", 8, "claude", "opus", 7774L, 1662113584L, 3738393L, 1070065L, null, 734L),
        VisualUsageRow("usage-agent-claude", 7, "claude", "opus", 12796L, 2695600187L, 6507863L, 1910850L, null, 1030L),
        VisualUsageRow("usage-agent-claude", 6, "claude", "opus", 6794L, 1420664861L, 5305485L, 1281352L, null, 882L),
        VisualUsageRow("usage-agent-claude", 5, "claude", "opus", 4736L, 914374579L, 2810714L, 516807L, null, 652L),
        VisualUsageRow("usage-agent-claude", 4, "claude", "opus", 6120L, 1288213805L, 3281272L, 798459L, null, 636L),
        VisualUsageRow("usage-agent-claude", 3, "claude", "opus", 8252L, 1814826817L, 3782610L, 1175485L, null, 755L),
        VisualUsageRow("usage-agent-claude", 2, "claude", "fable", 3290L, 832404686L, 2809089L, 726126L, null, 235L),
        VisualUsageRow("usage-agent-claude", 2, "claude", "opus", 4629L, 960386996L, 2359222L, 668017L, null, 421L),
        VisualUsageRow("usage-agent-claude", 1, "claude", "fable", 0L, 0L, 0L, 0L, null, 7L),
        VisualUsageRow("usage-agent-claude", 1, "claude", "opus", 7916L, 1529256957L, 3524327L, 920815L, null, 800L),
        VisualUsageRow("usage-agent-claude", 0, "claude", "opus", 4532L, 1017185642L, 1882071L, 592163L, null, 446L),
        VisualUsageRow("usage-agent-codex", 24, "codex", "gpt-6.1-sol", 107097L, 3257216L, null, 10360L, 917L, 60L),
        VisualUsageRow("usage-agent-codex", 23, "codex", "gpt-6.1-sol", 580158L, 59657856L, null, 94374L, 39965L, 395L),
        VisualUsageRow("usage-agent-codex", 22, "codex", "gpt-6.1-sol", 1398084L, 148138240L, null, 151640L, 37726L, 908L),
        VisualUsageRow("usage-agent-codex", 21, "codex", "gpt-6.1-sol", 966691L, 116168704L, null, 141136L, 54380L, 610L),
        VisualUsageRow("usage-agent-codex", 20, "codex", "gpt-6.1-sol", 3070948L, 298170880L, null, 415635L, 164685L, 1571L),
        VisualUsageRow("usage-agent-codex", 19, "codex", "gpt-6.1-sol", 1048483L, 141688960L, null, 69744L, 9038L, 499L),
        VisualUsageRow("usage-agent-codex", 18, "codex", "gpt-6.1-sol", 964188L, 59277568L, null, 61388L, 13836L, 316L),
        VisualUsageRow("usage-agent-codex", 17, "codex", "gpt-6.1-sol", 1250249L, 94347520L, null, 91137L, 25132L, 425L),
        VisualUsageRow("usage-agent-codex", 16, "codex", "gpt-6.1-sol", 417988L, 84552704L, null, 52804L, 9637L, 297L),
        VisualUsageRow("usage-agent-codex", 15, "codex", "gpt-6.1-sol", 747814L, 79111424L, null, 93425L, 30906L, 375L),
        VisualUsageRow("usage-agent-codex", 14, "codex", "gpt-6.1-sol", 1473909L, 183462016L, null, 189779L, 50630L, 779L),
        VisualUsageRow("usage-agent-codex", 13, "codex", "gpt-6.1-sol", 564532L, 85210752L, null, 76399L, 12968L, 354L),
        VisualUsageRow("usage-agent-codex", 12, "codex", "gpt-6.1-sol", 1397121L, 376081536L, null, 307808L, 57607L, 1462L),
        VisualUsageRow("usage-agent-codex", 11, "codex", "gpt-6.1-sol", 2871291L, 519674112L, null, 531863L, 149878L, 2086L),
        VisualUsageRow("usage-agent-codex", 10, "codex", "gpt-6.1-sol", 1784608L, 192036480L, null, 184856L, 46999L, 757L),
        VisualUsageRow("usage-agent-codex", 9, "codex", "gpt-6.1-sol", 2125541L, 370127872L, null, 288942L, 76553L, 1471L),
        VisualUsageRow("usage-agent-codex", 8, "codex", "gpt-6.1-sol", 3093598L, 361078272L, null, 408356L, 125120L, 1472L),
        VisualUsageRow("usage-agent-codex", 7, "codex", "gpt-6.1-sol", 2168854L, 210707328L, null, 176354L, 33903L, 842L),
        VisualUsageRow("usage-agent-codex", 5, "codex", "gpt-6.1-sol", 1356458L, 80531072L, null, 92497L, 25770L, 365L),
        VisualUsageRow("usage-agent-codex", 4, "codex", "gpt-6.1-sol", 838545L, 129476864L, null, 92895L, 17707L, 494L),
        VisualUsageRow("usage-agent-codex", 3, "codex", "gpt-6.1-sol", 2006948L, 167919872L, null, 143288L, 27601L, 752L),
        VisualUsageRow("usage-agent-codex", 2, "codex", "gpt-6.1-sol", 3098915L, 278100864L, null, 369998L, 104851L, 1228L),
        VisualUsageRow("usage-agent-codex", 1, "codex", "gpt-6.1-sol", 1514057L, 112567552L, null, 138176L, 32258L, 533L),
        VisualUsageRow("usage-agent-codex", 0, "codex", "gpt-6.1-sol", 1448980L, 101374080L, null, 84944L, 9049L, 403L),
        VisualUsageRow("usage-agent-mixed", 29, "claude", "claude-opus-5-5", 1644L, 139549938L, 1213592L, 381454L, null, 66L),
        VisualUsageRow("usage-agent-mixed", 28, "claude", "claude-opus-5-5", 710L, 39931712L, 622044L, 133985L, null, 35L),
        VisualUsageRow("usage-agent-mixed", 27, "claude", "claude-opus-5-5", 1800L, 290028457L, 1028539L, 345987L, null, 168L),
        VisualUsageRow("usage-agent-mixed", 26, "claude", "claude-opus-5-5", 1008L, 193830376L, 1187211L, 325261L, null, 33L),
        VisualUsageRow("usage-agent-mixed", 25, "claude", "claude-opus-5-5", 684L, 45266292L, 535896L, 156154L, null, 19L),
        VisualUsageRow("usage-agent-mixed", 24, "claude", "claude-opus-5-5", 3874L, 798252664L, 2894859L, 681648L, null, 340L),
        VisualUsageRow("usage-agent-mixed", 23, "claude", "claude-opus-5-5", 3486L, 877070382L, 1455557L, 506992L, null, 480L),
        VisualUsageRow("usage-agent-mixed", 23, "builtin", "deepseek/deepseek-flash", 0L, 0L, 0L, 0L, 0L, 220L),
        VisualUsageRow("usage-agent-mixed", 23, "claude", "opus", 372L, 20568190L, 161983L, 40455L, null, 60L),
        VisualUsageRow("usage-agent-mixed", 22, "claude", "opus", 7706L, 1961491648L, 3914101L, 1348048L, null, 895L),
        VisualUsageRow("usage-agent-mixed", 21, "claude", "opus", 5514L, 1348864842L, 3366256L, 810751L, null, 809L),
        VisualUsageRow("usage-agent-mixed", 20, "claude", "opus", 6266L, 1465765160L, 3776644L, 1447546L, null, 418L),
        VisualUsageRow("usage-agent-mixed", 19, "claude", "opus", 2106L, 471547425L, 1237675L, 394288L, null, 204L),
        VisualUsageRow("usage-agent-mixed", 18, "claude", "opus", 2214L, 441958041L, 2615272L, 524262L, null, 122L),
        VisualUsageRow("usage-agent-mixed", 17, "claude", "opus", 5070L, 989852009L, 3485423L, 933384L, null, 399L),
        VisualUsageRow("usage-agent-mixed", 16, "claude", "opus", 5598L, 1397703027L, 3668305L, 938101L, null, 628L),
        VisualUsageRow("usage-agent-mixed", 15, "claude", "opus", 7417L, 1615823353L, 3504978L, 1275844L, null, 744L),
        VisualUsageRow("usage-agent-mixed", 14, "claude", "opus", 4430L, 981430256L, 2319144L, 906613L, null, 359L),
        VisualUsageRow("usage-agent-mixed", 13, "claude", "opus", 3147L, 420862154L, 1520116L, 458751L, null, 296L),
        VisualUsageRow("usage-agent-mixed", 12, "claude", "opus", 4412L, 951099520L, 2556177L, 791668L, null, 353L),
        VisualUsageRow("usage-agent-mixed", 11, "claude", "opus", 4463L, 1050931303L, 3944379L, 824186L, null, 363L),
        VisualUsageRow("usage-agent-mixed", 10, "claude", "opus", 5040L, 1002762481L, 3112975L, 926564L, null, 467L),
        VisualUsageRow("usage-agent-mixed", 9, "claude", "opus", 7611L, 1665097893L, 3736598L, 1385473L, null, 556L),
        VisualUsageRow("usage-agent-mixed", 8, "claude", "opus", 7918L, 1619769191L, 4139277L, 1336710L, null, 722L),
        VisualUsageRow("usage-agent-mixed", 7, "claude", "opus", 7505L, 1545060984L, 3996614L, 1211335L, null, 610L),
        VisualUsageRow("usage-agent-mixed", 6, "claude", "opus", 5669L, 1035360420L, 3041905L, 999968L, null, 452L),
        VisualUsageRow("usage-agent-mixed", 5, "claude", "opus", 4711L, 908148392L, 2312103L, 750362L, null, 390L),
        VisualUsageRow("usage-agent-mixed", 4, "claude", "opus", 5967L, 1256423538L, 2767435L, 769541L, null, 601L),
        VisualUsageRow("usage-agent-mixed", 3, "builtin", "deepseek/deepseek-flash", 0L, 0L, 0L, 0L, 0L, 387L),
        VisualUsageRow("usage-agent-mixed", 3, "claude", "opus", 6064L, 1200703370L, 3613461L, 899260L, null, 429L),
        VisualUsageRow("usage-agent-mixed", 2, "claude", "opus", 8422L, 1813725189L, 3724446L, 1181190L, null, 772L),
        VisualUsageRow("usage-agent-mixed", 1, "claude", "fable", 62L, 6046533L, 378232L, 7006L, null, 2L),
        VisualUsageRow("usage-agent-mixed", 1, "claude", "opus", 7308L, 1456997736L, 3957231L, 1176623L, null, 620L),
        VisualUsageRow("usage-agent-mixed", 0, "claude", "fable", 2270L, 498460762L, 2386046L, 440586L, null, 119L),
        VisualUsageRow("usage-agent-mixed", 0, "claude", "opus", 2434L, 524251117L, 1495038L, 364668L, null, 163L),
    )
