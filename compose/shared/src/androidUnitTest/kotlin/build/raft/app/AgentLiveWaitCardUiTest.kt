package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentLiveWaitView
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentActivityNow
import build.raft.app.members.MembersAgentActivityNowCard
import build.raft.app.members.MembersAgentLiveWaitSource
import build.raft.app.model.AgentBackgroundTaskBucket
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.model.AgentStatus
import build.raft.app.model.AgentToolStuck
import build.raft.app.model.Presence
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.StringDesc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the Activity overview's "now" card shows of an agent's wait (web
 * activityOverviewReadsOnce.behavior.test.tsx, botiverse/slock #19852). The words are
 * AgentLiveWaitWordsTest's.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp")
class AgentLiveWaitCardUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val secret = "deploy --token s3cret"
    private val command = AgentLiveWaitPhase.Tool("bash", "running_command", callId = "call-1", sinceMs = 0, openCount = 1)
    private val oneCommand = AgentLiveWaitBackground(commands = AgentBackgroundTaskBucket(1, 0))
    private val wait = MutableStateFlow<AgentLiveWaitView?>(null)
    private val source = MembersAgentLiveWaitSource(wait) { wait.value }
    private var running by mutableStateOf<AgentActivityTurn?>(null)
    private var indicator by mutableStateOf(workingIndicator("Running command…", "running_command"))
    private var reloads = 0

    private fun turn(vararg callIds: String) =
        agentActivityOverviewScreenshotState().running!!.copy(recentSteps = callIds.map { recentStep(it, secret) })

    private fun ComposeUiTest.card() =
        setContent {
            MigrationFixtureHost {
                Box(Modifier.width(358.dp)) {
                    MembersAgentActivityNowCard(
                        now = MembersAgentActivityNow(label = indicator.label, indicator = indicator),
                        finished = emptyList(),
                        running = running,
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        liveWait = source,
                        onReloadTurns = { reloads++ },
                    )
                }
            }
        }

    private fun ComposeUiTest.line(tag: String): String? {
        waitForIdle()
        return onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
            ?.config?.get(SemanticsProperties.Text)?.joinToString("") { it.text }
    }

    @Test
    fun theStepWithItsCommandAndTheWorkBesideItOnlyWhileReported() =
        runRobolectricComposeUiTest {
            running = turn("call-1")
            wait.value = liveWaitView(command, minutes = 4, background = oneCommand)
            card()
            assertEquals("Running command · 4 min $secret", line("agent-now-step"))
            assertEquals("Also running: 1 background command", line("agent-now-background"))
            // An older Computer reports nothing: the plain activity, also for a stuck call.
            indicator = indicator.copy(toolStuck = stuck)
            wait.value = null
            assertEquals("Running command…", line("agent-now-step"))
            assertNull(line("agent-now-background"))
            assertNull(line(AgentToolStuckNoticeTestTags.Text))
        }

    @Test
    fun someoneWithoutTheTurnsStepsSeesTheStepWithoutItsCommand() =
        runRobolectricComposeUiTest {
            running = turn()
            wait.value = liveWaitView(command, minutes = 4)
            card()
            assertEquals("Running command · 4 min", line("agent-now-step"))
        }

    @Test
    fun aStuckCallKeepsItsWarningInPlaceOfTheStep() =
        runRobolectricComposeUiTest {
            running = turn("call-1")
            indicator = indicator.copy(toolStuck = stuck)
            wait.value = liveWaitView(command, minutes = 12, quiet = 12)
            card()
            assertEquals("Stuck on bash · no output for 12 min · 1 message waiting", line(AgentToolStuckNoticeTestTags.Text))
            assertNull(line("agent-now-step"))
            assertNull(line(AgentToolStuckNoticeTestTags.Stop))
        }

    @Test
    fun backgroundWorkShowsWithoutARunningTurnAndNotOnceTheAgentIsIdle() =
        runRobolectricComposeUiTest {
            indicator = workingIndicator("Subagent working", "subagent_activity")
            wait.value = liveWaitView(null, background = oneCommand)
            card()
            assertNotNull(line("agent-now-headline"))
            assertNull(line("agent-now-step"))
            assertEquals("Also running: 1 background command", line("agent-now-background"))
            indicator = raftAgentStatusIndicatorState(AgentStatus.Online, Presence.Active, external = false)
            assertNull(line("agent-now-background"))
        }

    @Test
    fun whatAnEndedTurnWaitsForIsTheHeadlineAndTheStepUntilTheTurnsAreReadAgain() =
        runRobolectricComposeUiTest {
            indicator = workingIndicator("Waiting for 1 background task", "subagent_activity")
            wait.value = liveWaitView(null, background = oneCommand, backgroundMinutes = 3, turnEnded = true)
            card()
            assertEquals("Waiting for 1 background command · 3 min", line("agent-now-headline"))
            assertNull(line("agent-now-step"))
            assertNull(line("agent-now-background"))
            // The turn just ended and is still listed as running.
            running = turn("call-1")
            assertEquals("Waiting for 1 background command · 3 min", line("agent-now-step"))
            assertNull(line("agent-now-background"))
        }

    @Test
    fun aCallOpenedSinceTheTurnsWereReadBringsItsCommandOnce() =
        runRobolectricComposeUiTest {
            running = turn("call-0")
            wait.value = liveWaitView(command.copy(callId = "short"))
            card()
            mainClock.advanceTimeBy(500)
            wait.value = liveWaitView(command)
            waitForIdle()
            mainClock.advanceTimeBy(700)
            assertEquals(0, reloads, "a call that ended within a second asks for nothing")
            mainClock.advanceTimeBy(5_000)
            assertEquals(1, reloads)
            running = turn("call-1", "call-0")
            assertEquals("Running command $secret", line("agent-now-step"))
            mainClock.advanceTimeBy(5_000)
            assertEquals(1, reloads)
        }

    // Quiet 0 ms at a frame received "in the future": the shown minutes are the threshold's.
    private val stuck =
        AgentToolStuck(
            toolName = "bash",
            toolDetailKind = "running_command",
            quietSinceMs = 0L,
            thresholdMs = 12 * 60_000L,
            queuedMessages = 1,
            quietMillisAtFrame = 0L,
            receivedAtMs = Long.MAX_VALUE / 2,
        )
}
