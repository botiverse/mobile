package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentLiveWaitView
import build.raft.app.members.MembersAgentActivityNow
import build.raft.app.members.MembersAgentActivityNowCard
import build.raft.app.members.MembersAgentLiveWaitSource
import build.raft.app.model.AgentBackgroundTaskBucket
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.flow.flowOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM screenshots of what the Activity overview's "now" card says an agent waits on (web
 * AgentNowCard, botiverse/slock #19852) at phone width: a long command, quiet for a while, with its
 * text; a subagent beside a background command; waiting for the model. Russian has the longest
 * words. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h640dp-xxhdpi")
class AgentLiveWaitCardScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun remember() {
        previousLocale = StringDesc.localeType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun light() = capture("members.agent-activity.live-wait", RaftAppAppearance.Light, "en")

    @Test
    fun dark() = capture("members.agent-activity.live-wait.dark", RaftAppAppearance.Dark, "en")

    @Test
    fun russianLight() = capture("members.agent-activity.live-wait.ru", RaftAppAppearance.Light, "ru")

    @Test
    fun russianDark() = capture("members.agent-activity.live-wait.ru.dark", RaftAppAppearance.Dark, "ru")

    private fun capture(name: String, appearance: RaftAppAppearance, language: String) {
        StringDesc.localeType = StringDesc.LocaleType.Custom(language)
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            MigrationFixtureHost {
                Column(
                    Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val one = AgentBackgroundTaskBucket(1, 0)
                    val command = AgentLiveWaitPhase.Tool("bash", "running_command", callId = "call-1", sinceMs = 0, openCount = 1)
                    LiveWaitCard(liveWaitView(command, minutes = 24, quiet = 13))
                    LiveWaitCard(
                        liveWaitView(
                            AgentLiveWaitPhase.Tool("Task", "tool_started", callId = "call-2", sinceMs = 0, openCount = 3),
                            minutes = 12,
                            background = AgentLiveWaitBackground(subagents = one.copy(count = 2), commands = one),
                        )
                    )
                    LiveWaitCard(liveWaitView(AgentLiveWaitPhase.WaitingModel(0), minutes = 2))
                }
            }
        }
    }
}

private const val FixtureNowMillis = 1_781_872_140_000L

@Composable
private fun LiveWaitCard(wait: AgentLiveWaitView) {
    val running = agentActivityOverviewScreenshotState().running!!
    MembersAgentActivityNowCard(
        now = MembersAgentActivityNow(label = "Working", indicator = workingIndicator()),
        finished = emptyList(),
        running =
            running.copy(
                recentSteps =
                    listOf(
                        recentStep("call-1", "pnpm --filter @botiverse/raft-web test --run tests/liveWait.test.ts --reporter verbose --coverage")
                    )
            ),
        timeContext =
            RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = raftEpochDayForDate(2026, 6, 19),
                nowEpochMillis = FixtureNowMillis,
            ),
        liveWait = MembersAgentLiveWaitSource(flowOf(wait)) { wait },
        nowMillis = { FixtureNowMillis },
    )
}
