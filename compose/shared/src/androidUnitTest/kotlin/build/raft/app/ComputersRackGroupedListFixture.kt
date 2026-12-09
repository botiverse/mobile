package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import build.raft.app.data.COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE
import build.raft.app.data.ComputerReadinessAction
import build.raft.app.data.ComputerReadinessActor
import build.raft.app.data.ComputerReadinessAttention
import build.raft.app.data.ComputerReadinessAttentionItem
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.ComputersRackGroupBy
import build.raft.app.data.ComputersRackView
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.model.RaftTimeContext
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme

/**
 * artin's Computers page (dm #213), in small: computers named by prefix (artin-fluence-…,
 * artin-hostinger-…, lab-…) grouped by prefix, five usage runtimes across the fleet (Claude,
 * Codex, Grok, Antigravity, Kimi) and Other, and four of them needing an update, so the summary
 * would say "4 computers need attention".
 */
internal object ComputersRackGroupedListFixture {
    // 2026-11-10T12:00:00Z
    const val NOW = 1_794_312_000_000L

    private val update =
        ComputerReadinessAttention(
            count = 1,
            items =
                listOf(
                    ComputerReadinessAttentionItem(
                        code = COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE,
                        resource = ComputerReadinessResource.Computer,
                        actor = ComputerReadinessActor.ComputerOwner,
                        actorName = "artin",
                        action = ComputerReadinessAction.UpdateComputer,
                        agentCount = 1,
                    ),
                ),
            waitingAgents = 0,
        )
    private val fine = ComputerReadinessAttention(count = 0, items = emptyList(), waitingAgents = 0)

    private fun computer(id: String, runtimes: List<String>, attention: ComputerReadinessAttention) =
        SettingsComputerSnapshot(
            id = id,
            name = id,
            daemonVersion = "",
            computerVersion = if (attention.count > 0) "1.0.53" else "1.0.61",
            isComputer = true,
            online = true,
            latestComputerVersion = "1.0.61",
            runtimes = runtimes,
            canViewRuntimeUsage = true,
            serverNeedsAttention = attention.count > 0,
            attention = attention,
        )

    val computers: List<SettingsComputerSnapshot> =
        listOf(
            computer("artin-fluence-root", listOf("claude", "kimi"), update),
            computer("artin-fluence-claude", listOf("claude", "codex", "antigravity"), update),
            computer("artin-hostinger-root", listOf("grok", "opencode"), update),
            computer("artin-hostinger-codex", listOf("codex", "kimi"), update),
            computer("lab-gpu", listOf("claude", "codex", "grok", "antigravity", "kimi", "gemini"), fine),
        )

    private fun loaded(provider: String, ratio: Double) =
        RuntimeAccountUsageLoad.Loaded(
            RuntimeAccountUsageRead.Available(
                stale = false,
                snapshot =
                    RuntimeAccountUsageSnapshot(
                        provider,
                        null,
                        listOf(
                            RuntimeAccountUsageAccount(
                                accountKey = "acct",
                                planLabel = "Max",
                                identityLabel = null,
                                health = RuntimeAccountUsageHealth.Ok,
                                windows = listOf(RuntimeAccountUsageWindow(id = "five_hour", label = "5h", status = RuntimeAccountUsageWindowStatus.Ok, usedRatio = ratio, resetsAt = null)),
                            ),
                        ),
                    ),
            ),
        )

    val usageLoads: Map<String, Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>> =
        mapOf(
            "artin-fluence-claude" to
                mapOf(
                    RuntimeAccountUsageProvider.Claude to loaded("claude", 0.42),
                    RuntimeAccountUsageProvider.Codex to loaded("codex", 0.04),
                ),
            "artin-hostinger-codex" to mapOf(RuntimeAccountUsageProvider.Codex to loaded("codex", 0.86)),
            "lab-gpu" to
                mapOf(
                    RuntimeAccountUsageProvider.Claude to loaded("claude", 0.12),
                    RuntimeAccountUsageProvider.Grok to loaded("grok", 0.3),
                    RuntimeAccountUsageProvider.Kimi to loaded("kimi", 0.55),
                ),
        )

    val toolbar = RaftComputersRackToolbarState(serverId = "server-1", groupBy = ComputersRackGroupBy.Prefix)

    @Composable
    fun Content(
        appearance: RaftAppearance,
        summaryInHeader: Boolean = false,
        onToolbarIntent: (RaftComputersRackToolbarIntent) -> Unit = {},
    ) {
        val time = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = NOW)
        RaftTheme(appearance = appearance) {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(time)) {
                RaftComputersTheme {
                    RaftSettingsComputersContent(
                        model = raftComputersListModel(ScreenLoadState.Content(SettingsComputersSnapshot(computers = computers)), nowMillis = NOW),
                        onRetry = {},
                        onAddComputer = {},
                        onOpenComputer = {},
                        usageLoads = usageLoads,
                        rackView = ComputersRackView.List,
                        summaryInHeader = summaryInHeader,
                        toolbar = toolbar,
                        onToolbarIntent = onToolbarIntent,
                        serverId = "server-1",
                    )
                }
            }
        }
    }
}
