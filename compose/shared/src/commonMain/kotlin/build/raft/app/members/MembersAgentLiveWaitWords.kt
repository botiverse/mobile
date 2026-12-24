package build.raft.app.members

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.data.AgentActivityRecentStep
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentLiveWaitView
import build.raft.app.data.agentToolLogLabel
import build.raft.app.data.agentToolSemantic
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.resources.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import org.jetbrains.compose.resources.StringResource

/*
 * What an agent waits on, in the words of the Activity overview's "now" card (web
 * packages/web/src/components/agent/liveWaitWords.ts, botiverse/slock #19852
 * afd6a2b912e82c7bbaf82a280f5f24396b5d1ad9).
 */

/** Where the Activity overview reads one agent's wait: `SharedServerMembersStore.agentLiveWaitFlow` and its first value. */
internal class MembersAgentLiveWaitSource(
    val flow: Flow<AgentLiveWaitView?>,
    val current: () -> AgentLiveWaitView?,
)

@Composable
internal fun MembersAgentLiveWaitSource?.observed(): AgentLiveWaitView? {
    if (this == null) return null
    // Another agent's wait never shows while this one's is read.
    return key(this) { flow.collectAsState(initial = remember { current() }).value }
}

/** Web `LiveWaitWords`. */
internal data class AgentLiveWaitWords(
    /** The step it is on and, from its first whole minute on, for how long. */
    val step: StringDesc? = null,
    /** The command or input of that step, for whoever may read the turn's steps. */
    val stepDetail: String? = null,
    /** Background work beside the running turn. */
    val alongside: StringDesc? = null,
    /** Background work the ended turn still waits for and, from its first whole minute on, for how long. */
    val afterTurn: StringDesc? = null,
)

/** Shared detail kind of a runtime that says itself how its retry goes ("Reconnecting 2/5"). */
private const val AgentActivityDetailKindRuntimeReconnecting = "runtime_reconnecting"

/** Shared detail kind of a tool call that runs a command. */
private const val AgentActivityDetailKindRunningCommand = "running_command"

/**
 * Web `liveWaitWords`. All null when nothing is reported (an older Computer): the card then reads
 * its plain activity. Never "no output" where the runtime does not report output.
 *
 * [indicator] is the live status, for a runtime's own retry words. [steps] are the running turn's,
 * which the server gives to the agent's creator and the server's owners and admins only: the one
 * source of the command's text, by the call's id.
 *
 * Background work is [AgentLiveWaitWords.afterTurn] only when the Computer says the turn ended
 * (#proj-runtime:#179), never by the status text. An older Computer does not say so, and its
 * background work is always [AgentLiveWaitWords.alongside].
 */
internal fun agentLiveWaitWords(
    wait: AgentLiveWaitView?,
    indicator: RaftAgentStatusIndicatorState?,
    steps: List<AgentActivityRecentStep>,
): AgentLiveWaitWords {
    if (wait == null) return AgentLiveWaitWords()
    val phase = wait.phase
    val step =
        when (phase) {
            null -> null
            is AgentLiveWaitPhase.Tool -> {
                val more = phase.openCount - 1
                val tool = phase.words()
                // Beside the tool, not after the time: "2 min · +2 more" reads as more minutes.
                val calls =
                    when {
                        more <= 0 -> tool
                        more == 1 -> Res.string.agent_now_wait_more_one.format(tool)
                        else -> Res.string.agent_now_wait_more_other.format(tool, more)
                    }
                val line = calls.since(wait.phaseMinutes)
                if (wait.quietMinutes > 0 && !phase.outputUnreported) {
                    Res.string.agent_now_wait_quiet.format(line, wait.quietMinutes)
                } else {
                    line
                }
            }
            is AgentLiveWaitPhase.WaitingModel -> Res.string.agent_now_wait_model.desc().since(wait.phaseMinutes)
            is AgentLiveWaitPhase.Compacting -> Res.string.agent_activity_compacting_context.desc().since(wait.phaseMinutes)
            is AgentLiveWaitPhase.Retrying ->
                (indicator?.runtimeRetryWords()?.desc() ?: Res.string.agent_now_wait_retrying.desc()).since(wait.phaseMinutes)
        }
    val callId = (phase as? AgentLiveWaitPhase.Tool)?.callId
    val work = wait.background?.words()
    return AgentLiveWaitWords(
        step = step,
        stepDetail = callId?.let { id -> steps.firstOrNull { it.callId == id }?.detail },
        alongside = work?.takeUnless { wait.turnEnded }?.let { Res.string.agent_now_wait_alongside.format(it) },
        afterTurn =
            work?.takeIf { wait.turnEnded }?.let { Res.string.agent_now_wait_after_turn.format(it).since(wait.backgroundMinutes) },
    )
}

/** A known tool's label says what it does ("Reading file"); any other tool is named. */
private fun AgentLiveWaitPhase.Tool.words(): StringDesc {
    if (toolDetailKind == AgentActivityDetailKindRunningCommand) return Res.string.agent_now_wait_command.desc()
    val semantic = agentToolSemantic(toolName)
    // The call stays open for as long as the subagent works: its label, "Starting sub-agent", is true only at first.
    if (semantic == "spawn_subagent") return Res.string.agent_now_wait_subagent.desc()
    val label = agentToolLogLabel(toolName)
    return if (semantic != null) label.desc() else Res.string.agent_now_wait_tool.format(label)
}

private fun StringDesc.since(minutes: Long): StringDesc =
    if (minutes > 0) Res.string.agent_now_wait_since.format(this, minutes) else this

/** The runtime's own words while they are the status; a tool that ends meanwhile replaces them. */
private fun RaftAgentStatusIndicatorState.runtimeRetryWords(): String? =
    label.trim().takeIf {
        // Without a detail the label is the bare status name.
        detailKind?.trim() == AgentActivityDetailKindRuntimeReconnecting && it.isNotEmpty() && it != status?.label
    }

/** "2 subagents and 1 background command": what runs in the background, or null for none. */
private fun AgentLiveWaitBackground.words(): StringDesc? {
    fun count(count: Int?, one: StringResource, other: StringResource): StringDesc? =
        count?.let { if (it == 1) one.desc() else other.format(it) }
    val parts =
        listOfNotNull(
            count(subagents?.count, Res.string.agent_now_wait_subagents_one, Res.string.agent_now_wait_subagents_other),
            count(commands?.count, Res.string.agent_now_wait_commands_one, Res.string.agent_now_wait_commands_other),
            count(remoteTasks?.count, Res.string.agent_now_wait_remote_tasks_one, Res.string.agent_now_wait_remote_tasks_other),
        )
    if (parts.size < 2) return parts.firstOrNull()
    val first = parts.dropLast(1).reduce { list, part -> Res.string.agent_now_wait_comma.format(list, part) }
    return Res.string.agent_now_wait_and.format(first, parts.last())
}

/** How long a call is open before [MembersAgentOpenCallEffect] asks for its step: most calls end sooner. */
internal const val MembersAgentOpenCallReloadDelayMillis = 1_000L

/**
 * The turns load when a turn starts or ends, so a call opened since is not among the running turn's
 * steps, and its command would not show. Asks for the turns again ([onReload]) once per such call.
 */
@Composable
internal fun MembersAgentOpenCallEffect(wait: AgentLiveWaitView?, running: AgentActivityTurn?, onReload: () -> Unit) {
    val callId = (wait?.phase as? AgentLiveWaitPhase.Tool)?.callId
    val turn by rememberUpdatedState(running)
    val reload by rememberUpdatedState(onReload)
    LaunchedEffect(callId) {
        if (callId == null) return@LaunchedEffect
        delay(MembersAgentOpenCallReloadDelayMillis)
        if (turn?.recentSteps?.none { it.callId == callId } == true) reload()
    }
}
