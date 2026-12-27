package build.raft.app.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveState
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.DataResult
import build.raft.app.data.agentServerMoveRefusalSentence
import build.raft.app.data.isActiveServerMove
import build.raft.app.model.MemberId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal object AgentServerMoveTestTags {
    const val Action = "agent-server-move-action"
    const val Progress = "agent-server-move-progress"
    const val Failed = "agent-server-move-failed"
    const val CancelButton = "agent-server-move-cancel"
    const val CancelDialog = "agent-server-move-cancel-dialog"
    const val CancelConfirm = "agent-server-move-cancel-confirm"
    const val CancelError = "agent-server-move-cancel-error"
    const val Dialog = "agent-server-move-dialog"
    const val NoneText = "agent-server-move-none"
    const val ServerTrigger = "agent-server-move-server"
    const val NameInput = "agent-server-move-name"
    const val NameError = "agent-server-move-name-error"
    const val EnvVars = "agent-server-move-env-vars"
    const val Notes = "agent-server-move-notes"
    const val RunningWorkers = "agent-server-move-running-workers"
    const val ProblemBanner = "agent-server-move-problem"
    const val StartButton = "agent-server-move-start"
    const val ArchiveMovedTo = "agent-archive-moved-to"
    const val ArchiveMovedToLink = "agent-archive-moved-to-link"

    fun serverOption(serverId: String): String = "agent-server-move-server-option-$serverId"
}

/**
 * The agent's move to another server in its profile's Computer panel (web `AgentServerMoveStatus.tsx`,
 * botiverse/slock `#19923`): its current step and Cancel while active, or a warning banner when a
 * move failed within the last day for the person who started it.
 */
@Composable
internal fun AgentServerMoveStatus(
    agentId: MemberId,
    agentName: String,
    move: AgentServerMoveView,
    dataSource: AgentServerMoveDataSource?,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val scope = rememberCoroutineScope()
    val cancelFailedFallback = stringResource(Res.string.agent_server_move_cancel_failed)

    // Scoped to the specific move id whose Cancel was tapped so a later move never inherits it.
    var cancelForMoveId by remember(agentId.value) { mutableStateOf<String?>(null) }
    var canceling by remember(agentId.value) { mutableStateOf(false) }
    var cancelError by remember(agentId.value) { mutableStateOf<String?>(null) }

    if (!isActiveServerMove(move)) {
        RaftBanner(
            description =
                stringResource(
                    Res.string.agent_server_move_not_moved,
                    move.to?.server?.name.orEmpty(),
                    agentName,
                ),
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
            modifier =
                modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .testTag(AgentServerMoveTestTags.Failed),
        )
        return
    }

    val titleText =
        move.to?.server?.name?.takeIf { it.isNotBlank() }?.let { serverName ->
            stringResource(Res.string.agent_server_move_moving, serverName)
        } ?: stringResource(Res.string.agent_server_move_moving_elsewhere)
    val stepText =
        stringResource(
            if (move.state == AgentServerMoveState.Stopping) {
                Res.string.agent_server_move_stopping
            } else {
                Res.string.agent_server_move_copying
            }
        )

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .testTag(AgentServerMoveTestTags.Progress),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftSpinner(size = RaftSpinnerSize.Sm)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RaftText(
                text = titleText,
                style = typography.callout,
                color = colors.foreground,
            )
            RaftText(
                text = stepText,
                style = typography.caption,
                color = colors.foregroundMuted,
            )
        }
        RaftButton(
            text = stringResource(Res.string.common_cancel),
            onClick = {
                cancelForMoveId = move.id
                cancelError = null
            },
            variant = RaftButtonVariant.Default,
            size = RaftButtonSize.Md,
            enabled = dataSource != null && !canceling,
            modifier = Modifier.testTag(AgentServerMoveTestTags.CancelButton),
        )
    }

    if (cancelForMoveId == move.id && dataSource != null) {
        RaftDialog(
            onDismissRequest = {
                if (!canceling) {
                    cancelForMoveId = null
                    cancelError = null
                }
            },
            title = stringResource(Res.string.agent_migration_cancel_dialog_title),
            size = RaftDialogSize.Md,
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            modifier = Modifier.testTag(AgentServerMoveTestTags.CancelDialog),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.agent_migration_cancel_dialog_keep_action),
                    onClick = {
                        cancelForMoveId = null
                        cancelError = null
                    },
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !canceling,
                )
                RaftButton(
                    text = stringResource(Res.string.agent_migration_cancel_dialog_confirm),
                    onClick = {
                        if (canceling) return@RaftButton
                        canceling = true
                        cancelError = null
                        scope.launch {
                            try {
                                val result = dataSource.cancelServerMove(agentId, move.id)
                                if (result is DataResult.Content) {
                                    cancelForMoveId = null
                                    cancelError = null
                                } else {
                                    cancelError = agentServerMoveRefusalSentence(result) ?: cancelFailedFallback
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Throwable) {
                                cancelError = cancelFailedFallback
                            } finally {
                                canceling = false
                                onChanged()
                            }
                        }
                    },
                    variant = RaftButtonVariant.Warning,
                    size = RaftButtonSize.Lg,
                    enabled = !canceling,
                    loading = canceling,
                    loadingLabel = stringResource(Res.string.agent_migration_cancel_dialog_requesting),
                    modifier = Modifier.testTag(AgentServerMoveTestTags.CancelConfirm),
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RaftText(
                    text = stringResource(Res.string.agent_server_move_cancel_message, agentName),
                    style = typography.callout,
                    color = colors.foreground,
                )
                cancelError?.let { errorText ->
                    RaftBanner(
                        description = errorText,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(AgentServerMoveTestTags.CancelError),
                    )
                }
            }
        }
    }
}
