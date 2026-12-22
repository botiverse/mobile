package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentDmPolicyChoice
import build.raft.app.data.AgentDmPolicyDirection
import build.raft.app.data.AgentDmPolicyResult
import build.raft.app.data.AgentDmPolicySettings
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.ScreenError
import build.raft.app.data.choice
import build.raft.app.data.serverDefault
import build.raft.app.model.MemberId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSaveStatusState
import build.raft.designsystem.components.RaftSelect
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

internal const val AGENT_DM_POLICY_SECTION_TAG = "agent-dm-policy-controls"
internal const val AGENT_DM_POLICY_FAILED_TAG = "agent-dm-policy-controls-failed"

internal fun agentDmPolicyRowTag(direction: AgentDmPolicyDirection): String =
    "agent-dm-policy-${direction.name.lowercase()}-row"

internal fun agentDmPolicySelectTag(direction: AgentDmPolicyDirection): String =
    "agent-dm-policy-${direction.name.lowercase()}-select"

private sealed interface AgentDmPolicyLoadState {
    data object Loading : AgentDmPolicyLoadState
    data object Unavailable : AgentDmPolicyLoadState
    data class Failed(val error: ScreenError) : AgentDmPolicyLoadState
    data class Ready(val settings: AgentDmPolicySettings) : AgentDmPolicyLoadState
}

/**
 * The patch a direction's PATCH answer applies to the shown settings: only that direction's fields
 * and `canManage`, so a change to the other select still in flight keeps its own (web
 * `AgentDmPolicyControls` `handleSendChange` / `handleReceiveChange`).
 */
private fun AgentDmPolicySettings.withAnswer(
    direction: AgentDmPolicyDirection,
    answer: AgentDmPolicySettings,
): AgentDmPolicySettings =
    when (direction) {
        AgentDmPolicyDirection.Send ->
            copy(
                sendOverride = answer.sendOverride,
                serverSendDefault = answer.serverSendDefault,
                effectiveSend = answer.effectiveSend,
                canManage = answer.canManage,
            )
        AgentDmPolicyDirection.Receive ->
            copy(
                receiveOverride = answer.receiveOverride,
                serverReceiveDefault = answer.serverReceiveDefault,
                effectiveReceive = answer.effectiveReceive,
                canManage = answer.canManage,
            )
    }

/**
 * Agent page › Channels & DMs › the agent DMs section's Can send / Can receive choices
 * (`agent_dm_policy_v0`, web `AgentDmPolicyControls.tsx`, slock #19731): Default (On|Off) / On /
 * Off per direction, applied at once. A change shows straight away; if it fails the select goes
 * back to what it was and the row says so. A 403 or 404 hides the section without an error.
 *
 * Only composed when the flag is on for this server: with it off nothing here runs, so no request.
 */
@Composable
internal fun MembersAgentDmPolicySection(
    agentId: MemberId,
    agentsApiClient: RaftAgentsApiClient,
    modifier: Modifier = Modifier,
) {
    var reloadNonce by remember(agentId) { mutableIntStateOf(0) }
    var loadState by remember(agentId) { mutableStateOf<AgentDmPolicyLoadState>(AgentDmPolicyLoadState.Loading) }
    val pending = remember(agentId) { mutableStateMapOf<AgentDmPolicyDirection, AgentDmPolicyChoice>() }
    val failures = remember(agentId) { mutableStateMapOf<AgentDmPolicyDirection, ScreenError>() }
    val sequence = remember(agentId) { mutableMapOf<AgentDmPolicyDirection, Int>() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(agentId, reloadNonce, agentsApiClient) {
        loadState = AgentDmPolicyLoadState.Loading
        loadState =
            when (val result = agentsApiClient.agentDmPolicy(agentId)) {
                is AgentDmPolicyResult.Ready -> AgentDmPolicyLoadState.Ready(result.settings)
                AgentDmPolicyResult.Unavailable -> AgentDmPolicyLoadState.Unavailable
                is AgentDmPolicyResult.Failed -> AgentDmPolicyLoadState.Failed(result.error)
            }
    }

    when (val state = loadState) {
        AgentDmPolicyLoadState.Unavailable -> return
        is AgentDmPolicyLoadState.Failed -> {
            Column(
                modifier = modifier.fillMaxWidth().testTag(AGENT_DM_POLICY_FAILED_TAG),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RaftBanner(
                    description = stringResource(Res.string.agent_dm_policy_load_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.common_retry),
                            onClick = { reloadNonce += 1 },
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                RaftTraceIdNote(traceId = state.error.traceId)
            }
            return
        }
        else -> Unit
    }

    val settings = (loadState as? AgentDmPolicyLoadState.Ready)?.settings
    val controlsEnabled = settings?.canManage == true
    val saveFailed = stringResource(Res.string.agent_dm_policy_save_failed)

    fun choose(direction: AgentDmPolicyDirection, next: AgentDmPolicyChoice) {
        val current = settings ?: return
        if (next == (pending[direction] ?: current.choice(direction))) return
        val seq = (sequence[direction] ?: 0) + 1
        sequence[direction] = seq
        pending[direction] = next
        failures.remove(direction)
        scope.launch {
            val result = agentsApiClient.updateAgentDmPolicy(agentId, direction, next)
            if (sequence[direction] != seq) return@launch
            when (result) {
                is AgentDmPolicyResult.Ready -> {
                    val shown = loadState as? AgentDmPolicyLoadState.Ready
                    if (shown != null) {
                        loadState = AgentDmPolicyLoadState.Ready(shown.settings.withAnswer(direction, result.settings))
                    }
                }
                // A refused change (role lost, agent gone) is a failed save here, not a hidden section.
                AgentDmPolicyResult.Unavailable -> failures[direction] = ScreenError(code = "agent_dm_policy_unavailable")
                is AgentDmPolicyResult.Failed -> failures[direction] = result.error
            }
            // Clearing the pending choice puts a failed select back on the stored value.
            pending.remove(direction)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth().testTag(AGENT_DM_POLICY_SECTION_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            AgentDmPolicyDirection.entries.forEachIndexed { index, direction ->
                AgentDmPolicyRow(
                    direction = direction,
                    value = pending[direction] ?: settings?.choice(direction) ?: AgentDmPolicyChoice.Default,
                    // Web shows "Default (on)" until the settings arrive (`serverSendDefault ?? true`).
                    serverDefault = settings?.serverDefault(direction) ?: true,
                    enabled = controlsEnabled,
                    failure = failures[direction],
                    failedMessage = saveFailed,
                    divider = index > 0,
                    onChoose = { next -> choose(direction, next) },
                )
            }
        }
        RaftText(
            text = stringResource(Res.string.agent_dm_policy_footnote),
            style = RaftTheme.typography.caption,
            color = RaftTheme.colors.foregroundMuted,
        )
    }
}

@Composable
private fun AgentDmPolicyRow(
    direction: AgentDmPolicyDirection,
    value: AgentDmPolicyChoice,
    serverDefault: Boolean,
    enabled: Boolean,
    failure: ScreenError?,
    failedMessage: String,
    divider: Boolean,
    onChoose: (AgentDmPolicyChoice) -> Unit,
) {
    val title =
        when (direction) {
            AgentDmPolicyDirection.Send -> stringResource(Res.string.agent_dm_policy_can_send_title)
            AgentDmPolicyDirection.Receive -> stringResource(Res.string.agent_dm_policy_can_receive_title)
        }
    val description =
        when (direction) {
            AgentDmPolicyDirection.Send -> stringResource(Res.string.agent_dm_policy_can_send_description)
            AgentDmPolicyDirection.Receive -> stringResource(Res.string.agent_dm_policy_can_receive_description)
        }
    val labels =
        mapOf(
            AgentDmPolicyChoice.Default to
                stringResource(
                    if (serverDefault) Res.string.agent_dm_policy_option_default_on else Res.string.agent_dm_policy_option_default_off
                ),
            AgentDmPolicyChoice.On to stringResource(Res.string.agent_dm_policy_option_on),
            AgentDmPolicyChoice.Off to stringResource(Res.string.agent_dm_policy_option_off),
        )
    RaftListRow(
        title = title,
        modifier = Modifier.testTag(agentDmPolicyRowTag(direction)),
        variant = RaftListRowVariant.Plain,
        titleMaxLines = 2,
        description = description,
        wrapDescription = true,
        divider = divider,
        saveStatus = if (failure != null) RaftSaveStatusState.Failed(failedMessage) else RaftSaveStatusState.Idle,
        trailing = {
            RaftSelect(
                value = value,
                options = AgentDmPolicyChoice.entries,
                onValueChange = onChoose,
                optionLabel = { labels.getValue(it) },
                modifier = Modifier.testTag(agentDmPolicySelectTag(direction)),
                enabled = enabled,
                label = title,
                fit = true,
            )
        },
    )
    if (failure != null) {
        RaftTraceIdNote(failure.traceId, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
    }
}
