package build.raft.app.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.AgentStateReadLogCursor
import build.raft.app.data.AgentStateReadLogEntry
import build.raft.app.data.MobileUiErrorCode
import build.raft.app.data.MobileUiErrorSurface
import build.raft.app.data.StateHistoryAgent
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftLocalizedShortDateTime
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
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

internal const val AGENT_STATE_HISTORY_READS_TAG = "state-history-reads"
internal const val AGENT_STATE_HISTORY_READS_EMPTY_TAG = "state-history-reads-empty"
internal const val AGENT_STATE_HISTORY_READS_RETRY_TAG = "state-history-reads-retry"
internal const val AGENT_STATE_HISTORY_READS_MORE_TAG = "state-history-reads-more"
internal const val SETTINGS_STATE_HISTORY_READS_SECTION_TAG = "agent-state-reads-section"

internal sealed interface AgentStateReadLogUiState {
    data object Loading : AgentStateReadLogUiState
    data class Ready(
        val reads: List<AgentStateReadLogEntry>,
        val nextBefore: AgentStateReadLogCursor?,
        val loadingMore: Boolean = false,
        val moreFailed: Boolean = false,
    ) : AgentStateReadLogUiState
    data class Failed(val traceId: String? = null) : AgentStateReadLogUiState
    data object Forbidden : AgentStateReadLogUiState
}

internal fun resolveStateHistoryAgentLabel(
    ref: AgentStateReadAgentRef,
    agentsById: Map<String, StateHistoryAgent>,
): String =
    agentsById[ref.id]?.label?.takeIf { it.isNotBlank() } ?: ref.name

/**
 * Server-wide agent state-history read log (`slock#18339` `StateReadLog.tsx`), newest first:
 * every read the caller may see, formatted as `"reader → target"`.
 */
@Composable
internal fun StateReadLogSection(
    state: AgentStateReadLogUiState,
    agentLabel: (AgentStateReadAgentRef) -> String,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    uiErrorRoute: String,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    if (state is AgentStateReadLogUiState.Forbidden) return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier = modifier.fillMaxWidth().testTag(AGENT_STATE_HISTORY_READS_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftText(
            text = stringResource(Res.string.agent_state_history_reads_title),
            style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foregroundMuted,
        )
        when (state) {
            AgentStateReadLogUiState.Loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    RaftSpinner()
                }
            }
            is AgentStateReadLogUiState.Failed -> {
                RaftBanner(
                    description = AnnotatedString(stringResource(Res.string.agent_state_history_reads_load_failed)),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.agent_state_history_retry),
                            onClick = onRetry,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(AGENT_STATE_HISTORY_READS_RETRY_TAG),
                        )
                    },
                    content =
                        if (!state.traceId.isNullOrBlank()) {
                            {
                                RaftTraceIdNote(
                                    traceId = state.traceId,
                                    uiErrorSurface = MobileUiErrorSurface.ScreenError,
                                    uiErrorRoute = uiErrorRoute,
                                    uiErrorCode = MobileUiErrorCode.Unknown,
                                )
                            }
                        } else {
                            null
                        },
                )
            }
            is AgentStateReadLogUiState.Ready -> {
                if (state.reads.isEmpty()) {
                    RaftText(
                        text = stringResource(Res.string.agent_state_history_reads_empty),
                        style = typography.callout,
                        color = colors.foregroundHint,
                        modifier = Modifier.padding(vertical = 4.dp).testTag(AGENT_STATE_HISTORY_READS_EMPTY_TAG),
                    )
                } else {
                    RaftListRowGroup(Modifier.fillMaxWidth()) {
                        state.reads.forEachIndexed { index, read ->
                            val title =
                                stringResource(
                                    Res.string.agent_state_history_pair,
                                    agentLabel(read.reader),
                                    agentLabel(read.target),
                                )
                            val whenLabel = raftLocalizedShortDateTime(read.readAt, timeContext)
                            val fromLabel = raftLocalizedShortDateTime(read.from, timeContext)
                            val toLabel = raftLocalizedShortDateTime(read.to, timeContext)
                            val meta =
                                stringResource(
                                    if (read.eventCount == 1) {
                                        Res.string.agent_state_history_reads_meta_one
                                    } else {
                                        Res.string.agent_state_history_reads_meta_other
                                    },
                                    whenLabel,
                                    fromLabel,
                                    toLabel,
                                    read.eventCount,
                                )
                            RaftListRow(
                                title = title,
                                description = meta,
                                wrapDescription = true,
                                variant = RaftListRowVariant.Plain,
                                titleMaxLines = 2,
                                divider = index > 0,
                            )
                        }
                    }
                }
                if (state.moreFailed) {
                    RaftBanner(
                        description = AnnotatedString(stringResource(Res.string.agent_state_history_reads_more_failed)),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                }
                if (state.nextBefore != null) {
                    RaftButton(
                        text =
                            stringResource(
                                if (state.loadingMore) {
                                    Res.string.common_loading
                                } else {
                                    Res.string.agent_state_history_reads_more
                                },
                            ),
                        onClick = onLoadMore,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        enabled = !state.loadingMore,
                        loading = state.loadingMore,
                        modifier = Modifier.testTag(AGENT_STATE_HISTORY_READS_MORE_TAG),
                    )
                }
            }
            AgentStateReadLogUiState.Forbidden -> Unit
        }
    }
}
