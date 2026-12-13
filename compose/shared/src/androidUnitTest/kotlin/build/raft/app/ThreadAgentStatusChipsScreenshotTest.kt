package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.formatFailedTurnNotice
import build.raft.app.data.substituteFailedTurnTemplate
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.thread.ThreadAgentStatusWorkingRow
import build.raft.app.thread.ThreadAgentTypingUi
import build.raft.app.thread.ThreadFailedTurnLine
import build.raft.app.thread.ThreadFailedTurnRow
import build.raft.app.thread.ThreadFailedTurnsUi
import build.raft.app.thread.rememberAgentFailedTurnStrings
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Agent status chips above the composer (#proj-mobile:#640, option C, `agent_status_chips_v0` on),
 * top to bottom: 1 agent working, 3 working (the full sentence alone); 1 agent couldn't reply (its
 * reason, then Retry after the divider), 3 couldn't reply (faces + count + ›); 3 + 3 (the
 * failure, then the working chip stepped down); 1 failure + 2 working. Phone and wide, light and
 * dark, and two long languages (ru, zh-CN) where the working chip steps down to faces + count.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class ThreadAgentStatusChipsScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test fun phoneLight() = capture("thread.agent-status-chips", RaftAppAppearance.Light)

    @Test fun phoneDark() = capture("thread.agent-status-chips.dark", RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "ru-w390dp-h360dp-xxhdpi")
    fun phoneRussian() = capture("thread.agent-status-chips.ru", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h360dp-xxhdpi")
    fun phoneChinese() = capture("thread.agent-status-chips.zh-cn", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h360dp-mdpi")
    fun wideLight() = capture("thread.agent-status-chips.wide", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h360dp-mdpi")
    fun wideDark() = capture("thread.agent-status-chips.wide.dark", RaftAppAppearance.Dark)

    @Composable
    private fun States() {
        val source = remember { workingSource() }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThreadAgentStatusWorkingRow(typing = working(1, source))
            ThreadAgentStatusWorkingRow(typing = working(3, source))
            FailedLine(listOf(niko()), typing = null)
            FailedLine(listOf(niko(), lagoon(), kirby()), typing = null)
            FailedLine(listOf(niko(), lagoon(), kirby()), typing = working(3, source))
            FailedLine(listOf(niko()), typing = working(2, source))
        }
    }

    @Composable
    private fun FailedLine(rows: List<ThreadFailedTurnRow>, typing: ThreadAgentTypingUi?) {
        ThreadFailedTurnLine(failedTurns = failedTurns(rows), agentTyping = typing, onMeasuredHeightDp = {}, chips = true)
    }

    private fun working(count: Int, source: RaftWorkingNowSource) =
        ThreadAgentTypingUi(serverId = "srv-1", agents = emptyList(), working = workingAgents.take(count), workingNow = source)

    private fun workingSource() =
        RaftWorkingNowSource(
            serverId = "srv-1",
            items = MutableStateFlow(workingAgents),
            agentStatusResolver = EmptyRaftAgentStatusResolver,
            subscriptions = null,
            onOpenAgent = {},
        )

    @Composable
    private fun niko() = row("agent-niko", "Niko", AgentFailedTurnFailureClass.RuntimeError, canManage = true)

    @Composable
    private fun lagoon() = row("agent-lagoon", "Lagoon", AgentFailedTurnFailureClass.AuthError, canManage = false)

    @Composable
    private fun kirby() = row("agent-kirby", "Kirby", AgentFailedTurnFailureClass.ProviderServerError, canManage = true)

    @Composable
    private fun row(
        agentId: String,
        agentName: String,
        failureClass: AgentFailedTurnFailureClass,
        canManage: Boolean,
    ): ThreadFailedTurnRow {
        val notice =
            AgentFailedTurnNotice(
                turnId = "turn-$agentId",
                agentId = MemberId(agentId),
                serverId = ServerId("srv-1"),
                channelId = ChannelId("ch-1"),
                parentMessageId = null,
                failureClass = failureClass,
                resetsAt = null,
                partialOutput = false,
                canRetry = true,
                canManage = canManage,
                managerDisplayName = "Martin".takeIf { !canManage },
                providerName = "Claude",
                runtimeName = "Claude Code",
                authKind = null,
                createdAt = "2026-12-02T10:00:00.000Z",
            )
        return ThreadFailedTurnRow(
            notice = notice,
            agentId = agentId,
            agentName = agentName,
            avatarWireValue = null,
            formatted = formatFailedTurnNotice(rememberAgentFailedTurnStrings(), notice, agentName, nowMs = 0L),
            retrying = false,
            rawDetailState = null,
        )
    }

    @Composable
    private fun failedTurns(rows: List<ThreadFailedTurnRow>): ThreadFailedTurnsUi {
        val strings = rememberAgentFailedTurnStrings()
        val template = if (rows.size == 1) strings.multipleTriggerOne else strings.multipleTriggerOther
        return ThreadFailedTurnsUi(
            serverId = "srv-1",
            rows = rows,
            multipleTriggerLabel = template.substituteFailedTurnTemplate(mapOf("count" to rows.size.toString())),
            popoverTitle = strings.popoverTitle,
            detailSectionLabel = "Details",
            detailLoadingLabel = "Loading details…",
            copyDetailsLabel = "Copy details",
            viewLogsLabel = strings.actionViewLogs,
            resetConfirmTitle = "Reset session?",
            resetConfirmBodyTemplate = "{agent}",
            resetSessionLabel = strings.actionResetSession,
            onRetry = { _, _ -> },
            onLoadRawDetail = {},
            onCopyDetails = {},
            onOpenAgent = {},
            onResetSession = { _, _ -> },
        )
    }

    private fun capture(name: String, appearance: RaftAppAppearance) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize().background(RaftColor.Canvas).padding(vertical = 12.dp)) {
                        States()
                    }
                }
            }
        }
    }
}

private val workingAgents =
    listOf(
        RaftLiveAgentActivityItem("agent-tenny", "Tenny", null, AgentStatus.Working, startedAt = 1),
        RaftLiveAgentActivityItem("agent-mo", "Mo", null, AgentStatus.Working, startedAt = 2),
        RaftLiveAgentActivityItem("agent-reef", "Reef", null, AgentStatus.Thinking, startedAt = 3),
    )
