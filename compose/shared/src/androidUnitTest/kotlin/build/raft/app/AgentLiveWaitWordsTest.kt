package build.raft.app

import build.raft.app.data.AgentActivityRecentStep
import build.raft.app.data.AgentLiveWaitView
import build.raft.app.members.agentLiveWaitWords
import build.raft.app.model.AgentBackgroundTaskBucket
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.model.AgentStatus
import build.raft.app.model.Presence
import build.raft.app.resources.StringDesc
import build.raft.app.resources.resolve
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What an agent waits on, in words (web packages/web/tests/liveWait.test.ts, botiverse/slock #19852
 * afd6a2b912e82c7bbaf82a280f5f24396b5d1ad9). How the minutes are counted is AgentLiveWaitTest's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentLiveWaitWordsTest {
    private val originalLocaleType = StringDesc.localeType

    @BeforeTest
    fun english() = language("en")

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private fun language(tag: String) {
        StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
    }

    private val command = AgentLiveWaitPhase.Tool("bash", "running_command", callId = "call-1", sinceMs = 0, openCount = 1)

    private fun tool(name: String, openCount: Int = 1) =
        AgentLiveWaitPhase.Tool(name, "tool_started", callId = "other", sinceMs = 0, openCount = openCount)

    private fun step(
        phase: AgentLiveWaitPhase?,
        minutes: Long = 0,
        quiet: Long = 0,
        detail: String? = null,
        detailKind: String? = null,
    ): String? =
        agentLiveWaitWords(liveWaitView(phase, minutes, quiet), workingIndicator(detail, detailKind), emptyList()).step?.resolve()

    private fun alongside(background: AgentLiveWaitBackground): String? =
        agentLiveWaitWords(liveWaitView(null, background = background), workingIndicator(), emptyList()).alongside?.resolve()

    @Test
    fun aCommandSaysHowLongItRunsAndHowLongItIsQuiet() {
        assertEquals("Running command · 4 min · no output for 3 min", step(command, minutes = 4, quiet = 3))
        assertEquals("Running command", step(command))
        // Nobody knows whether it prints: nothing is said about it.
        assertEquals("Running command · 4 min", step(command.copy(outputUnreported = true), minutes = 4, quiet = 3))
    }

    @Test
    fun aKnownToolReadsByItsLabelAndAnyOtherIsNamed() {
        assertEquals("Reading file · 2 min", step(tool("Read"), minutes = 2))
        assertEquals("Using create_issue and 2 more tool calls · 2 min", step(tool("mcp__linear__create_issue", openCount = 3), minutes = 2))
        assertEquals("Searching code and 1 more tool call", step(tool("Grep", openCount = 2)))
        // Its call is open for as long as the subagent works: not "Starting sub-agent".
        assertEquals("Running subagent · 12 min", step(tool("Task"), minutes = 12))
    }

    @Test
    fun waitingForTheModelCompactingAndRetryingReadAsWhatTheyAre() {
        assertEquals("Waiting for the model", step(AgentLiveWaitPhase.WaitingModel(0), detail = "Tool finished", detailKind = "tool_end"))
        assertEquals("Waiting for the model · 2 min", step(AgentLiveWaitPhase.WaitingModel(0), minutes = 2))
        assertEquals("Compacting context… · 3 min", step(AgentLiveWaitPhase.Compacting(0), minutes = 3))
        val retrying = AgentLiveWaitPhase.Retrying(0)
        assertEquals("Reconnecting 2/5 · 2 min", step(retrying, 2, detail = "Reconnecting 2/5", detailKind = "runtime_reconnecting"))
        assertEquals("Retrying the model request · 2 min", step(retrying, 2, detail = "Tool finished", detailKind = "tool_end"))
        // The kind without words of its own: the label is only the status name.
        assertEquals("Retrying the model request", step(retrying, detailKind = "runtime_reconnecting"))
    }

    @Test
    fun theCommandComesOnlyFromTheStepOfTheSameCall() {
        val indicator = workingIndicator(detail = "Running deploy --token s3cret", detailKind = "running_command")
        fun detail(phase: AgentLiveWaitPhase, vararg steps: AgentActivityRecentStep) =
            agentLiveWaitWords(liveWaitView(phase), indicator, steps.toList()).stepDetail
        assertEquals("pnpm test", detail(command, recentStep("call-2", "ls"), recentStep("call-1", "pnpm test")))
        assertNull(detail(command, recentStep("call-2", "ls")))
        assertNull(detail(command.copy(callId = null), recentStep(null, "ls")))
        // Someone who may not read the turns has no steps.
        assertNull(detail(command))
        assertNull(detail(AgentLiveWaitPhase.WaitingModel(0), recentStep("call-1", "pnpm test")))
    }

    @Test
    fun backgroundWorkIsCountedAndJoined() {
        fun some(count: Int) = AgentBackgroundTaskBucket(count, oldestStartedAtMs = 0)
        val all = AgentLiveWaitBackground(some(2), some(1), some(1))
        assertEquals("Also running: 1 subagent", alongside(AgentLiveWaitBackground(subagents = some(1))))
        assertEquals("Also running: 2 subagents and 1 background command", alongside(all.copy(remoteTasks = null)))
        assertEquals("Also running: 2 subagents, 1 background command and 1 MCP task", alongside(all))
        language("zh-CN")
        assertEquals("同时在运行：2 个子 Agent、1 个后台命令、1 个 MCP 任务", alongside(all))
        // Russian takes few / many, for the count and not for the words before it.
        language("ru")
        assertEquals("Также выполняется: 5 субагентов и 3 фоновые команды", alongside(AgentLiveWaitBackground(some(5), some(3))))
        assertEquals("Выполняется команда и ещё 5 вызовов инструментов · 2 мин", step(command.copy(openCount = 6), minutes = 2))
    }

    @Test
    fun anEndedTurnWaitsForItsBackgroundWorkOnlyWhenTheComputerSaysSo() {
        val two = AgentLiveWaitBackground(subagents = AgentBackgroundTaskBucket(2, oldestStartedAtMs = 0))
        // What an older Computer's status text says is not read.
        val indicator = workingIndicator("Waiting for 2 background tasks", "subagent_activity")
        fun words(minutes: Long, ended: Boolean) =
            agentLiveWaitWords(liveWaitView(null, background = two, backgroundMinutes = minutes, turnEnded = ended), indicator, emptyList())
        assertEquals("Waiting for 2 subagents", words(0, ended = true).afterTurn?.resolve())
        assertEquals("Waiting for 2 subagents · 5 min", words(5, ended = true).afterTurn?.resolve())
        assertNull(words(5, ended = true).alongside)
        assertNull(words(5, ended = false).afterTurn)
        assertEquals("Also running: 2 subagents", words(5, ended = false).alongside?.resolve())
        language("zh-CN")
        assertEquals("正在等待 2 个子 Agent", words(0, ended = true).afterTurn?.resolve())
    }
}

internal fun liveWaitView(
    phase: AgentLiveWaitPhase?,
    minutes: Long = 0,
    quiet: Long = 0,
    background: AgentLiveWaitBackground? = null,
    backgroundMinutes: Long = 0,
    turnEnded: Boolean = false,
) =
    AgentLiveWaitView(
        phase = phase,
        phaseMinutes = minutes,
        quietMinutes = quiet,
        background = background,
        backgroundMinutes = backgroundMinutes,
        subagentsReported = true,
        turnEnded = turnEnded,
    )

internal fun workingIndicator(detail: String? = null, detailKind: String? = null) =
    raftAgentStatusIndicatorState(AgentStatus.Working, Presence.Active, statusLabel = detail, external = false).copy(detailKind = detailKind)

internal fun recentStep(callId: String?, detail: String) =
    AgentActivityRecentStep(id = "row:$callId", title = "Running command", detail = detail, startedAtEpochMillis = 0, callId = callId)
