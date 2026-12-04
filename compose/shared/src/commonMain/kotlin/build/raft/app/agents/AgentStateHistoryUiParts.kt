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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.AgentStateReadGrant
import build.raft.app.data.AgentStateReadLogCursor
import build.raft.app.data.AgentStateReadLogEntry
import build.raft.app.data.MobileUiErrorCode
import build.raft.app.data.MobileUiErrorSurface
import build.raft.app.data.StateHistoryAgent
import build.raft.app.data.StateHistoryGrantRefusalKind
import build.raft.app.data.StateHistoryLoadStatus
import build.raft.app.data.stateReaderCandidates
import build.raft.app.data.stateTargetCandidates
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.model.MemberKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftLocalizedShortDateTime
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftDialogSurface
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowText
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSelect
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

internal const val AGENT_STATE_HISTORY_SECTION_TAG = "agent-state-history-section"
internal const val AGENT_STATE_HISTORY_ADD_TAG = "agent-state-history-add"
internal const val AGENT_STATE_HISTORY_EMPTY_TAG = "agent-state-history-empty"
internal const val AGENT_STATE_HISTORY_RETRY_TAG = "agent-state-history-retry"
internal const val AGENT_STATE_HISTORY_REVOKE_TAG = "state-history-revoke"
internal const val AGENT_STATE_HISTORY_READS_TAG = "state-history-reads"
internal const val AGENT_STATE_HISTORY_READS_EMPTY_TAG = "state-history-reads-empty"
internal const val AGENT_STATE_HISTORY_READS_RETRY_TAG = "state-history-reads-retry"
internal const val AGENT_STATE_HISTORY_READS_MORE_TAG = "state-history-reads-more"
internal const val AGENT_STATE_HISTORY_GRANT_TARGET_TAG = "state-history-grant-target"
internal const val AGENT_STATE_HISTORY_GRANT_READER_TAG = "state-history-grant-reader"
internal const val AGENT_STATE_HISTORY_GRANT_DISCLOSURE_TAG = "state-history-grant-disclosure"
internal const val AGENT_STATE_HISTORY_GRANT_CONFIRM_TAG = "state-history-grant-confirm"
internal const val AGENT_STATE_HISTORY_REVOKE_CONFIRM_TAG = "state-history-revoke-confirm"
internal const val SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG = "agent-state-grants-section"
internal const val SETTINGS_STATE_HISTORY_GRANTS_NEW_TAG = "agent-state-grants-new"
internal const val SETTINGS_STATE_HISTORY_GRANTS_EMPTY_TAG = "agent-state-grants-empty"
internal const val SETTINGS_STATE_HISTORY_GRANTS_RETRY_TAG = "agent-state-grants-retry"

internal sealed interface AgentStateReadGrantsUiState {
    data object Loading : AgentStateReadGrantsUiState
    data class Ready(val grants: List<AgentStateReadGrant>) : AgentStateReadGrantsUiState
    data class Failed(val traceId: String? = null) : AgentStateReadGrantsUiState
    data object Forbidden : AgentStateReadGrantsUiState

    val status: StateHistoryLoadStatus
        get() =
            when (this) {
                Loading -> StateHistoryLoadStatus.Loading
                is Ready -> StateHistoryLoadStatus.Ready
                is Failed -> StateHistoryLoadStatus.Failed
                Forbidden -> StateHistoryLoadStatus.Forbidden
            }
}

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

    val status: StateHistoryLoadStatus
        get() =
            when (this) {
                Loading -> StateHistoryLoadStatus.Loading
                is Ready -> StateHistoryLoadStatus.Ready
                is Failed -> StateHistoryLoadStatus.Failed
                Forbidden -> StateHistoryLoadStatus.Forbidden
            }
}

internal fun resolveStateHistoryAgentLabel(
    ref: AgentStateReadAgentRef,
    agentsById: Map<String, StateHistoryAgent>,
): String =
    agentsById[ref.id]?.label?.takeIf { it.isNotBlank() } ?: ref.name

internal data class AgentStateHistoryRefusalStrings(
    val notGrantable: String,
    val selfPair: String,
    val forbidden: String,
    val fallback: String,
)

@Composable
internal fun rememberAgentStateHistoryRefusalStrings(): AgentStateHistoryRefusalStrings {
    val notGrantable = stringResource(Res.string.agent_state_history_grant_not_grantable)
    val selfPair = stringResource(Res.string.agent_state_history_grant_self_pair)
    val forbidden = stringResource(Res.string.agent_state_history_grant_forbidden)
    val fallback = stringResource(Res.string.agent_state_history_load_failed)
    return remember(notGrantable, selfPair, forbidden, fallback) {
        AgentStateHistoryRefusalStrings(
            notGrantable = notGrantable,
            selfPair = selfPair,
            forbidden = forbidden,
            fallback = fallback,
        )
    }
}

internal fun resolveStateGrantErrorMessage(
    refusalKind: StateHistoryGrantRefusalKind?,
    serverMessage: String?,
    strings: AgentStateHistoryRefusalStrings,
): String =
    when (refusalKind) {
        StateHistoryGrantRefusalKind.NotGrantable -> strings.notGrantable
        StateHistoryGrantRefusalKind.SelfPair -> strings.selfPair
        StateHistoryGrantRefusalKind.Forbidden -> strings.forbidden
        null -> serverMessage?.takeIf { it.isNotBlank() } ?: strings.fallback
    }

@Composable
internal fun StateReadGrantRow(
    serverId: String?,
    grant: AgentStateReadGrant,
    readerLabel: String,
    targetLabel: String?,
    divider: Boolean,
    onRevoke: (AgentStateReadGrant) -> Unit,
    timeContext: RaftTimeContext? = null,
    onClickTarget: (() -> Unit)? = null,
) {
    val whenLabel = raftLocalizedShortDateTime(grant.grantedAt, timeContext)
    val granterName = grant.grantedBy?.name?.takeIf { it.isNotBlank() }
    val subtitle =
        if (granterName != null) {
            stringResource(Res.string.agent_state_history_granted_by, granterName, whenLabel)
        } else {
            stringResource(Res.string.agent_state_history_granted_by_former, whenLabel)
        }
    val rowTitle =
        if (!targetLabel.isNullOrBlank()) {
            stringResource(Res.string.agent_state_history_pair, readerLabel, targetLabel)
        } else {
            readerLabel
        }
    val revokeContentDescription = stringResource(Res.string.agent_state_history_revoke_name, readerLabel)
    RaftListRow(
        title = rowTitle,
        subtitle = subtitle,
        text = RaftListRowText.Member,
        variant = RaftListRowVariant.Plain,
        titleMaxLines = 2,
        divider = divider,
        onClick = onClickTarget,
        leading = {
            RaftMemberAvatar(
                identity =
                    RaftMemberAvatarIdentity(
                        kind = MemberKind.Agent,
                        memberId = grant.reader.id,
                        serverId = serverId,
                    ),
                label = readerLabel,
                avatarSize = 35.dp,
            )
        },
        trailing = {
            RaftButton(
                text = stringResource(Res.string.agent_state_history_revoke),
                onClick = { onRevoke(grant) },
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                modifier =
                    Modifier
                        .testTag(AGENT_STATE_HISTORY_REVOKE_TAG)
                        .semantics { contentDescription = revokeContentDescription },
            )
        },
    )
}

@Composable
internal fun StateReadLogSection(
    state: AgentStateReadLogUiState,
    showTarget: Boolean,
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
                            val reader = agentLabel(read.reader)
                            val title =
                                if (showTarget) {
                                    stringResource(
                                        Res.string.agent_state_history_pair,
                                        reader,
                                        agentLabel(read.target),
                                    )
                                } else {
                                    reader
                                }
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

@Composable
internal fun GrantStateReadDialog(
    serverId: String,
    agents: List<StateHistoryAgent>,
    grants: List<AgentStateReadGrant>,
    fixedTarget: StateHistoryAgent?,
    granting: Boolean,
    errorMessage: String?,
    errorTraceId: String?,
    uiErrorRoute: String,
    onDismiss: () -> Unit,
    onConfirm: (reader: StateHistoryAgent, target: StateHistoryAgent) -> Unit,
) {
    var pickedTarget by remember(agents, fixedTarget) { mutableStateOf<StateHistoryAgent?>(null) }
    var pickedReader by remember(agents, grants, fixedTarget) { mutableStateOf<StateHistoryAgent?>(null) }
    val activeTarget = fixedTarget ?: pickedTarget
    val targetOptions =
        remember(agents, serverId, pickedReader) {
            stateTargetCandidates(agents = agents, serverId = serverId, readerId = pickedReader?.id)
                .sortedBy { it.label.lowercase() }
        }
    val readerOptions =
        remember(agents, grants, serverId, activeTarget) {
            stateReaderCandidates(
                agents = agents,
                serverId = serverId,
                targetId = activeTarget?.id,
                grants = grants,
            ).sortedBy { it.label.lowercase() }
        }
    val resolvedReader = readerOptions.firstOrNull { it.id == pickedReader?.id }
    val title =
        if (fixedTarget != null) {
            stringResource(Res.string.agent_state_history_grant_title_for, fixedTarget.label)
        } else {
            stringResource(Res.string.agent_state_history_grant_title)
        }

    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        size = RaftDialogSize.Md,
        dismissOnClickOutside = !granting,
        footer = {
            GrantStateReadDialogFooter(
                reader = resolvedReader,
                target = activeTarget,
                granting = granting,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
            )
        },
    ) {
        GrantStateReadDialogBody(
            fixedTarget = fixedTarget,
            targetOptions = targetOptions,
            selectedTarget = activeTarget,
            onSelectTarget = { nextTarget ->
                pickedTarget = nextTarget
                if (pickedReader?.id == nextTarget.id) {
                    pickedReader = null
                }
            },
            readerOptions = readerOptions,
            selectedReader = resolvedReader,
            onSelectReader = { pickedReader = it },
            granting = granting,
            errorMessage = errorMessage,
            errorTraceId = errorTraceId,
            uiErrorRoute = uiErrorRoute,
        )
    }
}

/** In-tree dialog surface variant of [GrantStateReadDialog] for Robolectric Compose UI tests. */
@Composable
internal fun GrantStateReadDialogSurface(
    serverId: String,
    agents: List<StateHistoryAgent>,
    grants: List<AgentStateReadGrant>,
    fixedTarget: StateHistoryAgent?,
    granting: Boolean,
    errorMessage: String?,
    errorTraceId: String?,
    uiErrorRoute: String,
    onDismiss: () -> Unit,
    onConfirm: (reader: StateHistoryAgent, target: StateHistoryAgent) -> Unit,
) {
    var pickedTarget by remember(agents, fixedTarget) { mutableStateOf<StateHistoryAgent?>(null) }
    var pickedReader by remember(agents, grants, fixedTarget) { mutableStateOf<StateHistoryAgent?>(null) }
    val activeTarget = fixedTarget ?: pickedTarget
    val targetOptions =
        remember(agents, serverId, pickedReader) {
            stateTargetCandidates(agents = agents, serverId = serverId, readerId = pickedReader?.id)
                .sortedBy { it.label.lowercase() }
        }
    val readerOptions =
        remember(agents, grants, serverId, activeTarget) {
            stateReaderCandidates(
                agents = agents,
                serverId = serverId,
                targetId = activeTarget?.id,
                grants = grants,
            ).sortedBy { it.label.lowercase() }
        }
    val resolvedReader = readerOptions.firstOrNull { it.id == pickedReader?.id }
    val title =
        if (fixedTarget != null) {
            stringResource(Res.string.agent_state_history_grant_title_for, fixedTarget.label)
        } else {
            stringResource(Res.string.agent_state_history_grant_title)
        }

    RaftDialogSurface(
        title = title,
        size = RaftDialogSize.Md,
        onClose = onDismiss,
        footer = {
            GrantStateReadDialogFooter(
                reader = resolvedReader,
                target = activeTarget,
                granting = granting,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
            )
        },
    ) {
        GrantStateReadDialogBody(
            fixedTarget = fixedTarget,
            targetOptions = targetOptions,
            selectedTarget = activeTarget,
            onSelectTarget = { nextTarget ->
                pickedTarget = nextTarget
                if (pickedReader?.id == nextTarget.id) {
                    pickedReader = null
                }
            },
            readerOptions = readerOptions,
            selectedReader = resolvedReader,
            onSelectReader = { pickedReader = it },
            granting = granting,
            errorMessage = errorMessage,
            errorTraceId = errorTraceId,
            uiErrorRoute = uiErrorRoute,
        )
    }
}

@Composable
private fun GrantStateReadDialogFooter(
    reader: StateHistoryAgent?,
    target: StateHistoryAgent?,
    granting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (reader: StateHistoryAgent, target: StateHistoryAgent) -> Unit,
) {
    RaftButton(
        text = stringResource(Res.string.common_cancel),
        onClick = onDismiss,
        variant = RaftButtonVariant.Ghost,
        size = RaftButtonSize.Lg,
        enabled = !granting,
    )
    RaftButton(
        text =
            stringResource(
                if (granting) {
                    Res.string.agent_state_history_grant_granting
                } else {
                    Res.string.agent_state_history_grant_confirm
                },
            ),
        onClick = {
            if (reader != null && target != null && reader.id != target.id) {
                onConfirm(reader, target)
            }
        },
        variant = RaftButtonVariant.Primary,
        size = RaftButtonSize.Lg,
        enabled = reader != null && target != null && reader.id != target.id && !granting,
        loading = granting,
        modifier = Modifier.testTag(AGENT_STATE_HISTORY_GRANT_CONFIRM_TAG),
    )
}

@Composable
private fun GrantStateReadDialogBody(
    fixedTarget: StateHistoryAgent?,
    targetOptions: List<StateHistoryAgent>,
    selectedTarget: StateHistoryAgent?,
    onSelectTarget: (StateHistoryAgent) -> Unit,
    readerOptions: List<StateHistoryAgent>,
    selectedReader: StateHistoryAgent?,
    onSelectReader: (StateHistoryAgent) -> Unit,
    granting: Boolean,
    errorMessage: String?,
    errorTraceId: String?,
    uiErrorRoute: String,
) {
    if (fixedTarget == null) {
        RaftField(
            label = stringResource(Res.string.agent_state_history_grant_target_label),
            enabled = targetOptions.isNotEmpty() && !granting,
        ) {
            RaftSelect(
                value = selectedTarget,
                options = targetOptions,
                onValueChange = onSelectTarget,
                optionLabel = { it.label },
                placeholder = stringResource(Res.string.agent_state_history_grant_target_placeholder),
                enabled = targetOptions.isNotEmpty() && !granting,
                modifier = Modifier.fillMaxWidth().testTag(AGENT_STATE_HISTORY_GRANT_TARGET_TAG),
            )
        }
    }
    val readerPlaceholder =
        if (readerOptions.isNotEmpty()) {
            stringResource(Res.string.agent_state_history_grant_reader_placeholder)
        } else {
            stringResource(Res.string.agent_state_history_grant_no_readers)
        }
    RaftField(
        label = stringResource(Res.string.agent_state_history_grant_reader_label),
        enabled = readerOptions.isNotEmpty() && !granting,
    ) {
        RaftSelect(
            value = selectedReader,
            options = readerOptions,
            onValueChange = onSelectReader,
            optionLabel = { it.label },
            placeholder = readerPlaceholder,
            enabled = readerOptions.isNotEmpty() && !granting,
            modifier = Modifier.fillMaxWidth().testTag(AGENT_STATE_HISTORY_GRANT_READER_TAG),
        )
    }
    val disclosureReader =
        selectedReader?.label ?: stringResource(Res.string.agent_state_history_grant_the_reader)
    val disclosureTarget =
        selectedTarget?.label ?: stringResource(Res.string.agent_state_history_grant_this_agent)
    RaftBanner(
        description =
            AnnotatedString(
                stringResource(
                    Res.string.agent_state_history_grant_disclosure,
                    disclosureReader,
                    disclosureTarget,
                ),
            ),
        status = RaftBannerStatus.Info,
        size = RaftBannerSize.Sm,
        live = false,
        modifier = Modifier.testTag(AGENT_STATE_HISTORY_GRANT_DISCLOSURE_TAG),
    )
    if (!errorMessage.isNullOrBlank()) {
        RaftBanner(
            description = AnnotatedString(errorMessage),
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
            content =
                if (!errorTraceId.isNullOrBlank()) {
                    {
                        RaftTraceIdNote(
                            traceId = errorTraceId,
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
}

@Composable
internal fun RevokeStateReadDialog(
    readerLabel: String,
    targetLabel: String,
    revoking: Boolean,
    errorMessage: String?,
    errorTraceId: String?,
    uiErrorRoute: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.agent_state_history_revoke_title, readerLabel, targetLabel),
        description = stringResource(Res.string.agent_state_history_revoke_message, readerLabel, targetLabel),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = !revoking,
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !revoking,
            )
            RaftButton(
                text =
                    stringResource(
                        if (revoking) {
                            Res.string.agent_state_history_revoking
                        } else {
                            Res.string.agent_state_history_revoke
                        },
                    ),
                onClick = onConfirm,
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                enabled = !revoking,
                loading = revoking,
                modifier = Modifier.testTag(AGENT_STATE_HISTORY_REVOKE_CONFIRM_TAG),
            )
        },
    ) {
        if (!errorMessage.isNullOrBlank()) {
            RaftBanner(
                description = AnnotatedString(errorMessage),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                content =
                    if (!errorTraceId.isNullOrBlank()) {
                        {
                            RaftTraceIdNote(
                                traceId = errorTraceId,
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
    }
}
