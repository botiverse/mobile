package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.FailedTurnRawDetailState
import build.raft.app.data.formatFailedTurnNotice
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.thread.ThreadFailedTurnDetailSheetSurfaceForFixture
import build.raft.app.thread.ThreadFailedTurnLine
import build.raft.app.thread.ThreadFailedTurnListSheetSurfaceForFixture
import build.raft.app.thread.ThreadFailedTurnRow
import build.raft.app.thread.ThreadFailedTurnsUi
import build.raft.app.thread.rememberAgentFailedTurnStrings
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Agent failed-turn notice (`failed_turn_notice`, web `AgentFailedTurnLine.tsx`) on a phone, light
 * and dark:
 * - `thread.failed-turn.line`: one failure in the line above the composer (Niko, a runtime error the
 *   viewer manages: the sentence, then the Retry and View logs text links), and under it two failures
 *   folded into the trigger ("2 agents couldn't reply" after their faces);
 * - `thread.failed-turn.detail`: the detail sheet of Niko's failure: name, sentence, the scrubbed
 *   diagnostics in a code block, View logs, then Copy details and Retry;
 * - `thread.failed-turn.list`: the sheet of the two failures, the second one telling a member who can
 *   fix it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h700dp-xxhdpi")
class ThreadFailedTurnScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun lineLight() = capture("thread.failed-turn.line", RaftAppAppearance.Light) { Line() }

    @Test
    fun lineDark() = capture("thread.failed-turn.line.dark", RaftAppAppearance.Dark) { Line() }

    @Test
    fun detailLight() = capture("thread.failed-turn.detail", RaftAppAppearance.Light) { Detail() }

    @Test
    fun detailDark() = capture("thread.failed-turn.detail.dark", RaftAppAppearance.Dark) { Detail() }

    @Test
    fun listLight() = capture("thread.failed-turn.list", RaftAppAppearance.Light) { ListSheet() }

    @Test
    fun listDark() = capture("thread.failed-turn.list.dark", RaftAppAppearance.Dark) { ListSheet() }

    @Composable
    private fun Line() {
        Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            ThreadFailedTurnLine(failedTurns = failedTurns(listOf(niko())), agentTyping = null, onMeasuredHeightDp = {})
            ThreadFailedTurnLine(failedTurns = failedTurns(listOf(niko(), lagoon())), agentTyping = null, onMeasuredHeightDp = {})
        }
    }

    @Composable
    private fun Detail() {
        val turns = failedTurns(listOf(niko()))
        ThreadFailedTurnDetailSheetSurfaceForFixture(turns, turns.rows[0])
    }

    @Composable
    private fun ListSheet() {
        ThreadFailedTurnListSheetSurfaceForFixture(failedTurns(listOf(niko(), lagoon())))
    }

    @Composable
    private fun niko(): ThreadFailedTurnRow =
        row(
            agentId = "agent-niko",
            agentName = "Niko",
            failureClass = AgentFailedTurnFailureClass.RuntimeError,
            canManage = true,
            raw = "RuntimeError: process exited with code 1\n  at runTurn (agentHost.ts:412)",
        )

    @Composable
    private fun lagoon(): ThreadFailedTurnRow =
        row(
            agentId = "agent-lagoon",
            agentName = "Lagoon",
            failureClass = AgentFailedTurnFailureClass.AuthError,
            canManage = false,
            managerDisplayName = "Martin",
        )

    @Composable
    private fun row(
        agentId: String,
        agentName: String,
        failureClass: AgentFailedTurnFailureClass,
        canManage: Boolean,
        managerDisplayName: String? = null,
        raw: String? = null,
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
                managerDisplayName = managerDisplayName,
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
            rawDetailState = raw?.let { FailedTurnRawDetailState.Loaded(it) },
        )
    }

    private fun failedTurns(rows: List<ThreadFailedTurnRow>) =
        ThreadFailedTurnsUi(
            serverId = "srv-1",
            rows = rows,
            multipleTriggerLabel = "${rows.size} agents couldn't reply",
            popoverTitle = "Couldn't reply",
            detailSectionLabel = "Details",
            detailLoadingLabel = "Loading details…",
            copyDetailsLabel = "Copy details",
            viewLogsLabel = "View logs",
            resetConfirmTitle = "Reset session?",
            resetConfirmBodyTemplate = "{agent}",
            resetSessionLabel = "Reset session",
            onRetry = { _, _ -> },
            onLoadRawDetail = {},
            onCopyDetails = {},
            onOpenAgent = {},
            onResetSession = { _, _ -> },
        )

    private fun capture(name: String, appearance: RaftAppAppearance, content: @Composable () -> Unit) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize().background(RaftColor.Canvas).padding(vertical = 16.dp)) {
                    content()
                }
            }
        }
    }
}
