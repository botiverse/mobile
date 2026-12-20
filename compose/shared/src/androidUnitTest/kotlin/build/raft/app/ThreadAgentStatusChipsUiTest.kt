package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.formatFailedTurnNotice
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.thread.ThreadAgentStatusRowHeight
import build.raft.app.thread.ThreadFailedTurnLine
import build.raft.app.thread.ThreadFailedTurnRow
import build.raft.app.thread.ThreadFailedTurnsUi
import build.raft.app.thread.rememberAgentFailedTurnStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * One agent's failure chip (`agent_status_chips_v0`, #proj-mobile:#640): the fix after the divider
 * runs in place, and the reason opens that one list row above the chips, in the overlay (artin,
 * #proj-mobile:7ebe2479), whose row opens the detail (sentence, hint, fix, View logs) in one more tap.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h700dp")
class ThreadAgentStatusChipsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun ComposeUiTest.showChip(
        retried: MutableList<String>,
        floatStack: ThreadComposerFloatStack? = null,
        canDismiss: MutableState<Boolean> = mutableStateOf(false),
        dismissed: MutableList<String> = mutableListOf(),
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager), LocalThreadComposerFloatStack provides floatStack) {
                RaftDesignSystemTheme {
                    val notice =
                        AgentFailedTurnNotice(
                            turnId = "turn-niko",
                            agentId = MemberId("agent-niko"),
                            serverId = ServerId("srv-1"),
                            channelId = ChannelId("ch-1"),
                            parentMessageId = null,
                            failureClass = AgentFailedTurnFailureClass.RuntimeError,
                            resetsAt = null,
                            partialOutput = false,
                            canRetry = true,
                            canManage = true,
                            managerDisplayName = null,
                            providerName = "Claude",
                            runtimeName = "Claude Code",
                            authKind = null,
                            createdAt = "2026-12-02T10:00:00.000Z",
                            canDismiss = canDismiss.value,
                        )
                    val strings = rememberAgentFailedTurnStrings()
                    val row =
                        ThreadFailedTurnRow(
                            notice = notice,
                            agentId = "agent-niko",
                            agentName = "Niko",
                            avatarWireValue = null,
                            formatted = formatFailedTurnNotice(strings, notice, "Niko", nowMs = 0L),
                            retrying = false,
                            rawDetailState = null,
                        )
                    val turns =
                        ThreadFailedTurnsUi(
                            serverId = "srv-1",
                            rows = listOf(row),
                            multipleTriggerLabel = "1 agent couldn't reply",
                            popoverTitle = strings.popoverTitle,
                            detailSectionLabel = "Details",
                            detailLoadingLabel = "Loading details…",
                            copyDetailsLabel = "Copy details",
                            viewLogsLabel = strings.actionViewLogs,
                            resetConfirmTitle = "Reset session?",
                            resetConfirmBodyTemplate = "{agent}",
                            resetSessionLabel = strings.actionResetSession,
                            onRetry = { n, _ -> retried += n.turnId },
                            onLoadRawDetail = {},
                            onCopyDetails = {},
                            onOpenAgent = {},
                            onResetSession = { _, _ -> },
                            dismissLabelTemplate = "Dismiss {agent}'s notice",
                            onDismiss = { n, _ -> dismissed += n.turnId },
                        )
                    Box(Modifier.fillMaxSize()) {
                        ThreadFailedTurnLine(
                            failedTurns = turns,
                            agentTyping = null,
                            onMeasuredHeightDp = {},
                            modifier = Modifier.align(Alignment.BottomCenter),
                            chips = true,
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.has(tag: String): Boolean = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** `#proj-runtime:#173`: the × shows only where the server allows a dismiss, and hides that failure. */
    @Test
    fun dismissShowsOnlyWithCanDismissAndDismissesThatFailure() =
        runRobolectricComposeUiTest {
            val canDismiss = mutableStateOf(false)
            val dismissed = mutableListOf<String>()
            showChip(mutableListOf(), canDismiss = canDismiss, dismissed = dismissed)
            assertTrue(!has("failed-turn-dismiss-agent-niko"), "no × without canDismiss (DMs, threads, older servers)")

            runOnIdle { canDismiss.value = true }
            waitForIdle()
            assertTrue(has("failed-turn-dismiss-agent-niko"), "the × shows with canDismiss")
            // The tag sits on the tooltip around the button; the button itself carries the name.
            onNode(hasContentDescription("Dismiss Niko's notice")).performClick()
            waitForIdle()
            assertEquals(listOf("turn-niko"), dismissed, "the × dismisses this failure")
        }

    @Test
    fun retryRunsInPlaceAndTheReasonOpensTheListThenTheDetail() =
        runRobolectricComposeUiTest {
            val retried = mutableListOf<String>()
            showChip(retried)
            onNode(hasTestTag("failed-turn-retry-agent-niko")).performClick()
            waitForIdle()
            assertEquals(listOf("turn-niko"), retried, "Retry on the chip retries")
            assertTrue(!has("agent-failed-turn-sheet"), "and opens nothing")

            onNode(hasTestTag("agent-failed-turn-sentence")).performClick()
            waitForIdle()
            assertTrue(has("agent-failed-turn-sheet"), "the reason opens its row above the chips")
            assertTrue(has("failed-turn-sheet-row-agent-niko"), "with this one row")

            onNode(hasTestTag("failed-turn-sheet-row-agent-niko")).performClick()
            waitForIdle()
            assertTrue(has("failed-turn-detail-copy"), "the row opens the detail")
        }

    /** The chips report how far up they reach on the float stack (for jump controls and Option A clearance). */
    @Test
    fun chipsTellTheComposerFloatStackHowFarUpTheyReach() =
        runRobolectricComposeUiTest {
            val stack = ThreadComposerFloatStack()
            showChip(mutableListOf(), stack)
            assertEquals(ThreadAgentStatusRowHeight, stack.occupiedAboveComposer, "the chip row")
            onNode(hasTestTag("agent-failed-turn-sentence")).performClick()
            waitForIdle()
            assertTrue(stack.occupiedAboveComposer > ThreadAgentStatusRowHeight, "the open row above the chips too: ${stack.occupiedAboveComposer}")
        }
}
