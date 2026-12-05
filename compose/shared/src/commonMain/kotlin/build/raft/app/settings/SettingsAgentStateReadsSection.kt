package build.raft.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.agents.AgentStateReadLogUiState
import build.raft.app.agents.SETTINGS_STATE_HISTORY_READS_SECTION_TAG
import build.raft.app.agents.StateReadLogSection
import build.raft.app.agents.resolveStateHistoryAgentLabel
import build.raft.app.data.AGENT_STATE_HISTORY_READS_PAGE_SIZE
import build.raft.app.data.AgentStateHistoryListResult
import build.raft.app.data.AgentStateHistoryRepository
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.StateHistoryAgent
import build.raft.app.data.appendStateReads
import build.raft.app.data.canSeeServerStateReads
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

private const val ADMIN_STATE_READS_ERROR_ROUTE = "settings_agent_state_reads"

/**
 * Native Settings > Administration > "Agent state history" section (`slock#18339`
 * `AgentStateReadsSection.tsx`): read-only server-wide read log for owners and admins.
 *
 * Agents now read other agents' states and times by their own server role (admin agents: all on
 * this server; member agents: none — no per-pair grants, `slock#18335`). A 403 hides the section
 * cleanly; malformed or failed payloads fail only this section with a retry banner.
 */
@Composable
internal fun AgentStateReadsSection(
    serverId: ServerId?,
    serverRole: String?,
    repository: AgentStateHistoryRepository,
    agents: List<StateHistoryAgent>,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    if (!canSeeServerStateReads(serverRole) || serverId == null || serverId.value.isBlank()) {
        return
    }

    val coroutineScope = rememberCoroutineScope()
    var readsReloadNonce by remember(serverId) { mutableIntStateOf(0) }
    var readsState by remember(serverId) {
        mutableStateOf<AgentStateReadLogUiState>(AgentStateReadLogUiState.Loading)
    }

    val agentsById = remember(agents) { agents.associateBy { it.id } }
    val resolveLabel: (AgentStateReadAgentRef) -> String = { ref -> resolveStateHistoryAgentLabel(ref, agentsById) }

    LaunchedEffect(serverId, readsReloadNonce, repository) {
        readsState = AgentStateReadLogUiState.Loading
        readsState =
            when (
                val result =
                    repository.listReads(
                        serverId = serverId,
                        limit = AGENT_STATE_HISTORY_READS_PAGE_SIZE,
                    )
            ) {
                is AgentStateHistoryListResult.Ready ->
                    AgentStateReadLogUiState.Ready(
                        reads = result.data.reads,
                        nextBefore = result.data.nextBefore,
                    )
                AgentStateHistoryListResult.Forbidden -> AgentStateReadLogUiState.Forbidden
                is AgentStateHistoryListResult.Failed -> AgentStateReadLogUiState.Failed(traceId = result.traceId)
            }
    }

    // A 403 (no longer an owner or admin) hides the section cleanly.
    if (readsState is AgentStateReadLogUiState.Forbidden) {
        return
    }

    AgentStateReadsSectionContent(
        readsState = readsState,
        agentLabel = resolveLabel,
        onRetryReads = { readsReloadNonce += 1 },
        onLoadMoreReads = {
            val ready = readsState as? AgentStateReadLogUiState.Ready ?: return@AgentStateReadsSectionContent
            val next = ready.nextBefore ?: return@AgentStateReadsSectionContent
            if (ready.loadingMore) return@AgentStateReadsSectionContent
            readsState = ready.copy(loadingMore = true, moreFailed = false)
            coroutineScope.launch {
                when (
                    val page =
                        repository.listReads(
                            serverId = serverId,
                            before = next,
                            limit = AGENT_STATE_HISTORY_READS_PAGE_SIZE,
                        )
                ) {
                    is AgentStateHistoryListResult.Ready -> {
                        val current = readsState as? AgentStateReadLogUiState.Ready ?: return@launch
                        readsState =
                            current.copy(
                                reads = appendStateReads(current.reads, page.data.reads),
                                nextBefore = page.data.nextBefore,
                                loadingMore = false,
                                moreFailed = false,
                            )
                    }
                    AgentStateHistoryListResult.Forbidden -> {
                        readsState = AgentStateReadLogUiState.Forbidden
                    }
                    is AgentStateHistoryListResult.Failed -> {
                        val current = readsState as? AgentStateReadLogUiState.Ready ?: return@launch
                        readsState = current.copy(loadingMore = false, moreFailed = true)
                    }
                }
            }
        },
        timeContext = timeContext,
        modifier = modifier,
    )
}

/**
 * Pure presentation body for Settings > Administration > "Agent state history" (read-only).
 */
@Composable
internal fun AgentStateReadsSectionContent(
    readsState: AgentStateReadLogUiState,
    agentLabel: (AgentStateReadAgentRef) -> String,
    onRetryReads: () -> Unit,
    onLoadMoreReads: () -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    SettingsFormSection(
        iconName = RaftLucideIconName.History,
        title = stringResource(Res.string.agent_state_history_admin_section),
        loading = readsState is AgentStateReadLogUiState.Loading,
    ) {
        Column(
            modifier = modifier.fillMaxWidth().testTag(SETTINGS_STATE_HISTORY_READS_SECTION_TAG),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            RaftText(
                text = stringResource(Res.string.agent_state_history_admin_description),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            StateReadLogSection(
                state = readsState,
                agentLabel = agentLabel,
                onRetry = onRetryReads,
                onLoadMore = onLoadMoreReads,
                uiErrorRoute = ADMIN_STATE_READS_ERROR_ROUTE,
                timeContext = timeContext,
            )
        }
    }
}
