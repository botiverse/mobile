package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.ComputerSizeStatus
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.model.MemberId
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialogSheetSurface
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Move dialog on the phone sheet with its always-open target list (web TargetComputerList,
 * botiverse/slock 424c5203 #11038; raft-design #767 / ChoiceList), light and dark:
 * - three computers: each with its quota line for the agent's runtime (Claude Code; a used-up
 *   5-hour window in the warning colour), its free memory, free disk and agents, and an ⓘ;
 *   one is offline (no memory or disk, "Offline · 2 agents");
 * - twelve computers: the search field above the list, which scrolls inside its frame; and the
 *   same with "tyz" typed, the chosen computer staying first above the matches;
 * - a Computer older than the memory report: no memory part on its line;
 * - quota lines in full (#proj-mobile:#572): breaking only between parts, a long plan inside
 *   itself, and artin's row (note, quota, seven marks, facts), in English and Chinese;
 * - nine runtimes on a row: all nine marks, no "+N" (#proj-mobile:#572), in English and Chinese;
 * - the details sheet of an online computer (its usage card, agents, memory and disk) and of an
 *   offline one (how long it has been offline, 2 agents, no memory or disk data).
 * Quota lines come through the real usage store from a fake transport ([PickerUsageApi]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h760dp-xxhdpi")
class AgentMigrationTargetListScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun threeLight() = dialog("agent.migration.targets.three", RaftAppAppearance.Light, threeComputers)

    @Test
    fun threeDark() = dialog("agent.migration.targets.three.dark", RaftAppAppearance.Dark, threeComputers)

    /** #proj-mobile 2786f208 (artin): a row with an owner note, a quota line, marks and facts keeps its marks whole. */
    @Test
    fun describedLight() = dialog("agent.migration.targets.described", RaftAppAppearance.Light, describedComputers)

    /** #proj-mobile:#572: a row with nine runtimes draws all nine marks, no "+N"; English and Chinese. */
    @Test
    fun nineMarksLight() = dialog("agent.migration.targets.nine-marks", RaftAppAppearance.Light, nineMarkComputers)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h760dp-xxhdpi")
    fun nineMarksChinese() = dialog("agent.migration.targets.nine-marks.zh", RaftAppAppearance.Light, nineMarkComputers)

    /**
     * #proj-mobile:#572 (Jasper, 2786f208 b88ea302): the quota line in full, breaking only between
     * its parts, each window on one line; a plan wider than the row breaks inside itself. With an
     * artin-like row: an owner's note, the quota line, seven marks and the facts.
     */
    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h760dp-xxhdpi")
    fun usageLineChinese() = dialog("agent.migration.targets.usage-line.zh", RaftAppAppearance.Light, usageLineComputers, usage = usageLineUsage)

    @Test
    fun usageLineLight() = dialog("agent.migration.targets.usage-line", RaftAppAppearance.Light, usageLineComputers, usage = usageLineUsage)

    /**
     * slock#19332 / raft-design#1696: the Move dialog's Computer info card sheet on a phone
     * (zh-CN), showing the clickable Computer title (olive-studio), the Claude Code usage section
     * with its explicit Refresh usage ghost icon button, meters, Updated line, Agents, Memory,
     * and Disk over the Move dialog sheet.
     */
    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h760dp-xxhdpi")
    fun detailsCardChinese() =
        RaftRobolectricScreenshot.capture("agent.migration.targets.card.zh", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            TargetsFixtureHost {
                val inputs = targetInputs(cardShotComputers)
                val state = AgentMigrationState(agentId = MemberId("agent-kirby"), loaded = true)
                val targets = agentMigrationTargets(inputs)
                val selected = "m-mbp"
                val usageAccess = rememberPickerAccess(cardShotUsage)
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().background(RaftTheme.colors.foreground.copy(alpha = 0.6f)).padding(top = 76.dp)) {
                        RaftDialogSheetSurface(
                            title = agentMigrationStartDialogTitle(inputs),
                            commitLabel = agentMigrationStartCommitLabel(state, inputs, selected),
                            onCommit = {},
                            onClose = {},
                            modifier = Modifier.fillMaxSize(),
                            commitVariant = RaftButtonVariant.Warning,
                        ) {
                            AgentMigrationStartForm(state, inputs, targets, selected, onSelect = {}, usage = usageAccess)
                        }
                    }
                    Box(
                        modifier = Modifier.fillMaxSize().background(RaftTheme.scrim),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        AgentMigrationTargetDetailsSurface(
                            computer = cardShotComputers[2],
                            agentRuntime = "claude",
                            usage = ComputerRuntimeUsageSheetState(oliveStudioUsage, loading = false),
                            timeContext = pickerTimeContext,
                            onOpenComputer = {},
                            onRefreshUsage = {},
                        )
                    }
                }
            }
        }

    private fun dialog(
        name: String,
        appearance: RaftAppAppearance,
        computers: List<AgentMigrationComputer>,
        query: String = "",
        usage: Map<String, String> = targetUsage,
    ) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            TargetsFixtureHost {
                val inputs = targetInputs(computers)
                val state = AgentMigrationState(agentId = MemberId("agent-ada"), loaded = true)
                val targets = agentMigrationTargets(inputs)
                val selected = agentMigrationResolvedTarget(null, targets, inputs.hostedAvailable)
                val usageAccess = rememberPickerAccess(usage)
                Column(Modifier.fillMaxSize().background(RaftTheme.colors.foreground.copy(alpha = 0.6f)).padding(top = 76.dp)) {
                    RaftDialogSheetSurface(
                        title = agentMigrationStartDialogTitle(inputs),
                        commitLabel = agentMigrationStartCommitLabel(state, inputs, selected),
                        onCommit = {},
                        onClose = {},
                        modifier = Modifier.fillMaxSize(),
                        commitVariant = RaftButtonVariant.Warning
                    ) {
                        AgentMigrationStartForm(state, inputs, targets, selected, onSelect = {}, usage = usageAccess, initialQuery = query)
                    }
                }
            }
        }

    private fun details(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            TargetsFixtureHost {
                Column(Modifier.fillMaxSize().background(RaftTheme.colors.foreground.copy(alpha = 0.6f))) {
                    AgentMigrationTargetDetailsSurface(
                        computer = threeComputers[1],
                        agentRuntime = "claude",
                        usage = ComputerRuntimeUsageSheetState(studioUsage, loading = false),
                        timeContext = pickerTimeContext,
                        modifier = Modifier.padding(top = 24.dp)
                    )
                    AgentMigrationTargetDetailsSurface(
                        computer = threeComputers[3],
                        agentRuntime = "claude",
                        usage = null,
                        timeContext = pickerTimeContext,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            }
        }
}

@Composable
private fun TargetsFixtureHost(content: @Composable () -> Unit) {
    MigrationFixtureHost {
        CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(pickerTimeContext)) { content() }
    }
}

private const val GB = 1024.0 * 1024.0 * 1024.0
private const val DECIMAL_GB = 1_000_000_000.0

private fun size(freeGb: Double, totalGb: Double) = ComputerSizeStatus(freeGb * GB, totalGb * GB)
private fun decimalSize(freeGb: Double, totalGb: Double) = ComputerSizeStatus(freeGb * DECIMAL_GB, totalGb * DECIMAL_GB)

/** The agent's own computer, then the targets; the viewer attached each target (usage visible). */
private fun target(
    id: String,
    name: String,
    memory: ComputerSizeStatus? = null,
    disk: ComputerSizeStatus? = null,
    agents: Int? = 0,
    online: Boolean = true,
    lastHeartbeat: String? = null,
    mine: Boolean = true,
    ownerName: String? = null,
    runtimes: List<String> = listOf("claude", "codex"),
    description: String? = null,
) = AgentMigrationComputer(
    id = id,
    name = name,
    isComputer = true,
    online = online,
    offline = !online,
    lastHeartbeat = lastHeartbeat,
    agentCount = agents,
    diskStatus = disk,
    memoryStatus = memory,
    attachedByCurrentUser = mine,
    mine = mine,
    ownerName = ownerName,
    runtimes = runtimes,
    description = description,
)

private const val SOURCE = "m-source"

private val threeComputers =
    listOf(
        target(SOURCE, "artin-debian-agent", agents = 4),
        target("m-1", "Studio Mac", memory = size(12.0, 32.0), disk = size(120.0, 500.0), agents = 3, mine = true, runtimes = listOf("claude", "codex")),
        // Seven runtimes: seven marks (#proj-mobile:#572), so its facts wrap whole under the marks (#proj-mobile:#533).
        target("m-2", "Lab Box", memory = size(3.4, 16.0), disk = size(48.2, 256.0), agents = 1, mine = false, ownerName = "Tao", runtimes = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "opencode")),
        // Offline for three hours at the fixture's now (2026-10-22T02:10Z).
        target("m-3", "Build Box", memory = size(8.0, 16.0), disk = size(30.0, 120.0), agents = 2, online = false, lastHeartbeat = "2026-10-21T23:10:00.000Z", mine = true, runtimes = listOf("claude"))
    )

// A row with every line (#proj-mobile 2786f208): the owner's note, the quota line, seven runtimes
// (seven marks) and the facts, each wrapping onto its own line; and a plain row.
private val describedComputers =
    listOf(
        target(SOURCE, "artin-debian-agent", agents = 4),
        target("m-1", "Studio Mac", memory = size(12.0, 32.0), disk = size(120.0, 500.0), agents = 3, runtimes = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "opencode")),
        target(
            "m-kopic",
            "fluence-claude",
            memory = size(24.6, 32.0),
            disk = size(230.0, 500.0),
            agents = 5,
            runtimes = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "opencode"),
            description = "claude dev@example.com",
        ),
    )

// #proj-mobile:#572: nine runtimes, nine marks (no "+N"); one row with an owner's note, one plain.
private val nineMarkRuntimes = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "cursor", "opencode", "qwen")

private val nineMarkComputers =
    listOf(
        target(SOURCE, "artin-debian-agent", agents = 4),
        target("m-1", "Studio Mac", memory = size(12.0, 32.0), disk = size(120.0, 500.0), agents = 3, runtimes = nineMarkRuntimes),
        target(
            "m-2",
            "Lab Box",
            memory = size(3.4, 16.0),
            disk = size(48.2, 256.0),
            agents = 1,
            mine = false,
            ownerName = "Tao",
            runtimes = nineMarkRuntimes,
            description = "claude dev@example.com",
        ),
    )

// #proj-mobile:#572: quota lines in full. m-1's plan is wider than the row by itself; m-2's plan
// fits and its windows move whole; m-artin is the row artin reported (note, quota, seven marks, facts).
private val usageLineComputers =
    listOf(
        target(SOURCE, "artin-debian-agent", agents = 4),
        target("m-1", "Studio Mac", memory = size(12.0, 32.0), disk = size(120.0, 500.0), agents = 3, runtimes = listOf("claude", "codex")),
        target("m-2", "Lab Box", memory = size(3.4, 16.0), disk = size(48.2, 256.0), agents = 1, runtimes = listOf("claude")),
        target(
            "m-artin",
            "artin-fluence-claude",
            memory = size(24.6, 32.0),
            disk = size(230.0, 500.0),
            agents = 5,
            runtimes = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "opencode"),
            description = "claude dev@example.com",
        ),
    )

private val usageLineUsage =
    mapOf(
        "m-1" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"ok","usedRatio":0.3,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.12,"resetsAt":"2026-10-27T04:10:00.000Z"}""",
                plan = "Max 20x · Opus 4.7 (1M context) · Team Premium seat, annual billing",
            ),
        "m-2" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"limit_reached","usedRatio":1,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.45,"resetsAt":"2026-10-27T04:10:00.000Z"}""",
                plan = "Max 20x Team Premium seat",
            ),
        "m-artin" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"ok","usedRatio":0.3,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.12,"resetsAt":"2026-10-27T04:10:00.000Z"}""",
                plan = "Max 20x Team Premium seat",
            ),
    )

// Labels as the Computer sends them for Claude (OAR); ids are opaque.
private val targetUsage =
    mapOf(
        "m-1" to
            claudeUsage(
                """{"id":"w0_a","label":"Current week (all models)","status":"ok","usedRatio":0.6,"resetsAt":"2026-10-27T04:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (Opus)","status":"ok","usedRatio":0.9,"resetsAt":"2026-10-27T04:10:00.000Z"}""",
                """{"id":"w2_c","label":"Current session","status":"ok","usedRatio":0.28,"resetsAt":"2026-10-22T05:10:00.000Z"}"""
            ),
        "m-2" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"limit_reached","usedRatio":1,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w3_d","label":"Current week (all models)","status":"ok","usedRatio":0.45,"resetsAt":"2026-10-27T04:10:00.000Z"}"""
            ),
        "m-kopic" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"ok","usedRatio":0.1,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.3,"resetsAt":"2026-10-27T04:10:00.000Z"}"""
            )
    )

private val studioUsage =
    RuntimeAccountUsageLoad.Loaded(
        RuntimeAccountUsageRead.Available(
            stale = false,
            snapshot =
                RuntimeAccountUsageSnapshot(
                    provider = "claude",
                    collectedAt = "2026-10-22T02:04:00.000Z",
                    accounts =
                        listOf(
                            RuntimeAccountUsageAccount(
                                "acct",
                                "Claude Max",
                                null,
                                RuntimeAccountUsageHealth.Ok,
                                listOf(
                                    RuntimeAccountUsageWindow("w2_c", "Current session", RuntimeAccountUsageWindowStatus.Ok, 0.28, "2026-10-22T05:10:00.000Z"),
                                    RuntimeAccountUsageWindow("w0_a", "Current week (all models)", RuntimeAccountUsageWindowStatus.Ok, 0.6, "2026-10-27T04:10:00.000Z"),
                                    RuntimeAccountUsageWindow("w1_b", "Current week (Opus)", RuntimeAccountUsageWindowStatus.Ok, 0.9, "2026-10-27T04:10:00.000Z")
                                )
                            )
                        )
                )
        )
    )

private val cardShotComputers =
    listOf(
        target(SOURCE, "olive-source", agents = 1),
        target("m-mbp", "olive-mbp", memory = size(19.8, 64.0), disk = decimalSize(600.0, 1000.0), agents = 2, mine = true, runtimes = listOf("claude", "codex")),
        target("m-studio", "olive-studio", memory = size(20.0, 64.0), disk = decimalSize(694.2, 1006.1), agents = 5, mine = true, runtimes = listOf("claude", "codex")),
    )

private val cardShotUsage =
    mapOf(
        "m-mbp" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"ok","usedRatio":0.38,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.20,"resetsAt":"2026-10-28T02:10:00.000Z"}""",
                plan = "Claude Max",
            ),
        "m-studio" to
            claudeUsage(
                """{"id":"w0_a","label":"Current session","status":"ok","usedRatio":0.15,"resetsAt":"2026-10-22T05:10:00.000Z"}""",
                """{"id":"w1_b","label":"Current week (all models)","status":"ok","usedRatio":0.10,"resetsAt":"2026-10-28T02:10:00.000Z"}""",
                plan = "Claude Max",
            ),
    )

private val oliveStudioUsage =
    RuntimeAccountUsageLoad.Loaded(
        RuntimeAccountUsageRead.Available(
            stale = false,
            snapshot =
                RuntimeAccountUsageSnapshot(
                    provider = "claude",
                    collectedAt = "2026-10-22T02:09:00.000Z",
                    accounts =
                        listOf(
                            RuntimeAccountUsageAccount(
                                "acct",
                                "Claude Max",
                                null,
                                RuntimeAccountUsageHealth.Ok,
                                listOf(
                                    RuntimeAccountUsageWindow("w0_a", "Current session", RuntimeAccountUsageWindowStatus.Ok, 0.15, "2026-10-22T05:10:00.000Z"),
                                    RuntimeAccountUsageWindow("w1_b", "Current week (all models)", RuntimeAccountUsageWindowStatus.Ok, 0.10, "2026-10-28T02:10:00.000Z"),
                                ),
                            ),
                        ),
                ),
        ),
    )

private fun targetInputs(computers: List<AgentMigrationComputer>) =
    AgentMigrationSectionInputs(
        sourceMachineId = SOURCE,
        computers = computers,
        hostedAvailable = false,
        proGate = RaftProGateDecision.Allowed,
        proGateChecking = false,
        onIntent = {},
        onOpenBilling = {},
        onCopy = {},
        formatTimestamp = { "Oct 22, 10:12" },
        onAgentPlacementChanged = {},
        agentRuntime = "claude"
    )
