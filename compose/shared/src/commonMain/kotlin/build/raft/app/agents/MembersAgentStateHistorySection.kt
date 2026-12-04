package build.raft.app.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AGENT_STATE_HISTORY_READS_PAGE_SIZE
import build.raft.app.data.AgentStateHistoryCreateResult
import build.raft.app.data.AgentStateHistoryListResult
import build.raft.app.data.AgentStateHistoryRepository
import build.raft.app.data.AgentStateHistoryRevokeResult
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.AgentStateReadGrant
import build.raft.app.data.AgentStateReadGrantRevokeOutcome
import build.raft.app.data.MobileUiErrorCode
import build.raft.app.data.MobileUiErrorSurface
import build.raft.app.data.StateHistoryAgent
import build.raft.app.data.StateHistorySectionAccess
import build.raft.app.data.appendStateReads
import build.raft.app.data.grantsOnTarget
import build.raft.app.data.stateHistorySectionAccess
import build.raft.app.data.stateHistorySectionShown
import build.raft.app.data.withStateReadGrant
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

private const val PROFILE_STATE_HISTORY_ERROR_ROUTE = "member_agent_state_history"

internal class AgentStateHistorySectionScope(
    val repository: AgentStateHistoryRepository,
    val serverId: ServerId,
    val serverRole: String?,
    val currentUserId: String?,
    val boundedProjection: Boolean,
    val targetAgent: StateHistoryAgent?,
    val serverAgents: List<StateHistoryAgent>,
    val timeContext: RaftTimeContext? = null,
)

internal val LocalAgentStateHistorySectionScope = compositionLocalOf<AgentStateHistorySectionScope?> { null }

/**
 * Stateful host for the Agent Profile's "State history access" section.
 *
 * Role gating and resilience:
 * - Owners and admins see active grants, read log, "Add reader", and "Revoke".
 * - The target agent's human creator (when not owner/admin) sees the section with "Revoke" only
 *   (no "Add reader"), and only if at least one list is non-empty or failed.
 * - Other members and Guests make zero requests and see nothing.
 * - A 403 on either list hides the section cleanly.
 * - Malformed responses fail only this section with a retry banner, never the profile screen.
 */
@Composable
internal fun AgentStateHistorySection(
    agentId: String,
    frame: @Composable (content: @Composable ColumnScope.() -> Unit) -> Unit,
) {
    val sectionScope = LocalAgentStateHistorySectionScope.current ?: return
    val serverId = sectionScope.serverId
    if (serverId.value.isBlank()) return
    val targetAgent = sectionScope.targetAgent?.takeIf { it.id == agentId } ?: return
    val access =
        stateHistorySectionAccess(
            role = sectionScope.serverRole,
            userId = sectionScope.currentUserId,
            agent = targetAgent,
            boundedProjection = sectionScope.boundedProjection,
        ) ?: return

    val coroutineScope = rememberCoroutineScope()
    var grantsReloadNonce by remember(serverId, agentId) { mutableIntStateOf(0) }
    var readsReloadNonce by remember(serverId, agentId) { mutableIntStateOf(0) }
    var grantsState by remember(serverId, agentId) {
        mutableStateOf<AgentStateReadGrantsUiState>(AgentStateReadGrantsUiState.Loading)
    }
    var readsState by remember(serverId, agentId) {
        mutableStateOf<AgentStateReadLogUiState>(AgentStateReadLogUiState.Loading)
    }
    var infoNote by remember(serverId, agentId) { mutableStateOf<String?>(null) }
    var grantDialogOpen by remember(serverId, agentId) { mutableStateOf(false) }
    var granting by remember(serverId, agentId) { mutableStateOf(false) }
    var grantError by remember(serverId, agentId) { mutableStateOf<Pair<String, String?>?>(null) }
    var revokeTarget by remember(serverId, agentId) { mutableStateOf<AgentStateReadGrant?>(null) }
    var revoking by remember(serverId, agentId) { mutableStateOf(false) }
    var revokeError by remember(serverId, agentId) { mutableStateOf<Pair<String, String?>?>(null) }

    val refusalStrings = rememberAgentStateHistoryRefusalStrings()
    val alreadyRevokedTemplate = stringResource(Res.string.agent_state_history_already_revoked, "%1\$s")
    val loadFailedFallback = stringResource(Res.string.agent_state_history_load_failed)

    val agentsById =
        remember(sectionScope.serverAgents, targetAgent) {
            buildMap {
                sectionScope.serverAgents.forEach { put(it.id, it) }
                put(targetAgent.id, targetAgent)
            }
        }
    val resolveLabel: (AgentStateReadAgentRef) -> String = { ref -> resolveStateHistoryAgentLabel(ref, agentsById) }

    LaunchedEffect(serverId, agentId, access, grantsReloadNonce, sectionScope.repository) {
        grantsState = AgentStateReadGrantsUiState.Loading
        grantsState =
            when (val result = sectionScope.repository.listGrants(serverId = serverId, agentId = agentId)) {
                is AgentStateHistoryListResult.Ready -> AgentStateReadGrantsUiState.Ready(result.data)
                AgentStateHistoryListResult.Forbidden -> AgentStateReadGrantsUiState.Forbidden
                is AgentStateHistoryListResult.Failed -> AgentStateReadGrantsUiState.Failed(traceId = result.traceId)
            }
    }

    LaunchedEffect(serverId, agentId, access, readsReloadNonce, sectionScope.repository) {
        readsState = AgentStateReadLogUiState.Loading
        readsState =
            when (
                val result =
                    sectionScope.repository.listReads(
                        serverId = serverId,
                        agentId = agentId,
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

    val rawGrants = (grantsState as? AgentStateReadGrantsUiState.Ready)?.grants
    val displayGrantsState =
        remember(grantsState, agentId) {
            when (val current = grantsState) {
                is AgentStateReadGrantsUiState.Ready ->
                    AgentStateReadGrantsUiState.Ready(grantsOnTarget(current.grants, agentId))
                else -> current
            }
        }
    val targetGrantCount = (displayGrantsState as? AgentStateReadGrantsUiState.Ready)?.grants?.size ?: 0
    val readCount = (readsState as? AgentStateReadLogUiState.Ready)?.reads?.size ?: 0

    if (!stateHistorySectionShown(access, grantsState.status, readsState.status, targetGrantCount, readCount)) {
        return
    }

    frame {
        MembersAgentStateHistorySectionContent(
            serverId = serverId.value,
            targetLabel = targetAgent.label,
            access = access,
            grantsState = displayGrantsState,
            readsState = readsState,
            infoNote = infoNote,
            agentLabel = resolveLabel,
            onDismissInfoNote = { infoNote = null },
            onRetryGrants = { grantsReloadNonce += 1 },
            onRetryReads = { readsReloadNonce += 1 },
            onLoadMoreReads = {
                val ready = readsState as? AgentStateReadLogUiState.Ready ?: return@MembersAgentStateHistorySectionContent
                val next = ready.nextBefore ?: return@MembersAgentStateHistorySectionContent
                if (ready.loadingMore) return@MembersAgentStateHistorySectionContent
                readsState = ready.copy(loadingMore = true, moreFailed = false)
                coroutineScope.launch {
                    when (
                        val page =
                            sectionScope.repository.listReads(
                                serverId = serverId,
                                agentId = agentId,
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
            onOpenGrantDialog = {
                infoNote = null
                grantError = null
                grantDialogOpen = true
            },
            onRequestRevoke = { grant ->
                revokeError = null
                revokeTarget = grant
            },
            timeContext = sectionScope.timeContext,
        )
    }

    if (grantDialogOpen && rawGrants != null && access == StateHistorySectionAccess.Manage) {
        GrantStateReadDialog(
            serverId = serverId.value,
            agents = sectionScope.serverAgents,
            grants = rawGrants,
            fixedTarget = targetAgent,
            granting = granting,
            errorMessage = grantError?.first,
            errorTraceId = grantError?.second,
            uiErrorRoute = PROFILE_STATE_HISTORY_ERROR_ROUTE,
            onDismiss = {
                if (!granting) {
                    grantDialogOpen = false
                    grantError = null
                }
            },
            onConfirm = { reader, target ->
                if (granting) return@GrantStateReadDialog
                granting = true
                grantError = null
                coroutineScope.launch {
                    when (
                        val result =
                            sectionScope.repository.createGrant(
                                serverId = serverId,
                                readerAgentId = reader.id,
                                targetAgentId = target.id,
                            )
                    ) {
                        is AgentStateHistoryCreateResult.Created -> {
                            granting = false
                            grantDialogOpen = false
                            infoNote = null
                            val current = grantsState as? AgentStateReadGrantsUiState.Ready
                            if (current != null) {
                                grantsState =
                                    AgentStateReadGrantsUiState.Ready(
                                        withStateReadGrant(current.grants, result.result.grant),
                                    )
                            } else {
                                grantsReloadNonce += 1
                            }
                        }
                        is AgentStateHistoryCreateResult.Failed -> {
                            granting = false
                            val message =
                                resolveStateGrantErrorMessage(
                                    refusalKind = result.refusalKind,
                                    serverMessage = result.serverMessage,
                                    strings = refusalStrings,
                                )
                            grantError = message to result.traceId
                        }
                    }
                }
            },
        )
    }

    revokeTarget?.let { grant ->
        val readerLabel = resolveLabel(grant.reader)
        RevokeStateReadDialog(
            readerLabel = readerLabel,
            targetLabel = targetAgent.label,
            revoking = revoking,
            errorMessage = revokeError?.first,
            errorTraceId = revokeError?.second,
            uiErrorRoute = PROFILE_STATE_HISTORY_ERROR_ROUTE,
            onDismiss = {
                if (!revoking) {
                    revokeTarget = null
                    revokeError = null
                }
            },
            onConfirm = {
                if (revoking) return@RevokeStateReadDialog
                revoking = true
                revokeError = null
                coroutineScope.launch {
                    when (val result = sectionScope.repository.revokeGrant(serverId = serverId, grantId = grant.id)) {
                        is AgentStateHistoryRevokeResult.Completed -> {
                            revoking = false
                            revokeTarget = null
                            if (result.outcome == AgentStateReadGrantRevokeOutcome.Gone) {
                                infoNote = alreadyRevokedTemplate.replace("%1\$s", readerLabel)
                                grantsReloadNonce += 1
                            } else {
                                infoNote = null
                                val current = grantsState as? AgentStateReadGrantsUiState.Ready
                                if (current != null) {
                                    grantsState =
                                        AgentStateReadGrantsUiState.Ready(
                                            current.grants.filterNot { it.id == grant.id },
                                        )
                                }
                            }
                        }
                        is AgentStateHistoryRevokeResult.Failed -> {
                            revoking = false
                            revokeError =
                                (result.serverMessage?.takeIf { it.isNotBlank() } ?: loadFailedFallback) to
                                    result.traceId
                        }
                    }
                }
            },
        )
    }
}

/**
 * Pure presentation body for the Agent Profile's "State history access" section.
 */
@Composable
internal fun MembersAgentStateHistorySectionContent(
    serverId: String?,
    targetLabel: String,
    access: StateHistorySectionAccess,
    grantsState: AgentStateReadGrantsUiState,
    readsState: AgentStateReadLogUiState,
    infoNote: String?,
    agentLabel: (AgentStateReadAgentRef) -> String,
    onDismissInfoNote: () -> Unit,
    onRetryGrants: () -> Unit,
    onRetryReads: () -> Unit,
    onLoadMoreReads: () -> Unit,
    onOpenGrantDialog: () -> Unit,
    onRequestRevoke: (AgentStateReadGrant) -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(modifier = modifier.fillMaxWidth().testTag(AGENT_STATE_HISTORY_SECTION_TAG)) {
        RaftSectionEyebrow(
            text = stringResource(Res.string.agent_state_history_section),
            modifier = Modifier.padding(bottom = 12.dp),
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = stringResource(Res.string.agent_state_history_description, targetLabel),
                        style = typography.callout,
                        color = colors.foregroundMuted,
                        modifier = Modifier.weight(1f),
                    )
                    if (access == StateHistorySectionAccess.Manage) {
                        RaftButton(
                            text = stringResource(Res.string.agent_state_history_add),
                            onClick = onOpenGrantDialog,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            enabled = grantsState is AgentStateReadGrantsUiState.Ready,
                            modifier = Modifier.testTag(AGENT_STATE_HISTORY_ADD_TAG),
                        )
                    }
                }

                if (!infoNote.isNullOrBlank()) {
                    RaftBanner(
                        description = AnnotatedString(infoNote),
                        status = RaftBannerStatus.Info,
                        size = RaftBannerSize.Sm,
                        live = false,
                        onDismiss = onDismissInfoNote,
                    )
                }

                when (grantsState) {
                    AgentStateReadGrantsUiState.Loading -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            RaftSpinner()
                        }
                    }
                    is AgentStateReadGrantsUiState.Failed -> {
                        RaftBanner(
                            description = AnnotatedString(stringResource(Res.string.agent_state_history_load_failed)),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            action = {
                                RaftButton(
                                    text = stringResource(Res.string.agent_state_history_retry),
                                    onClick = onRetryGrants,
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    modifier = Modifier.testTag(AGENT_STATE_HISTORY_RETRY_TAG),
                                )
                            },
                            content =
                                if (!grantsState.traceId.isNullOrBlank()) {
                                    {
                                        RaftTraceIdNote(
                                            traceId = grantsState.traceId,
                                            uiErrorSurface = MobileUiErrorSurface.ScreenError,
                                            uiErrorRoute = PROFILE_STATE_HISTORY_ERROR_ROUTE,
                                            uiErrorCode = MobileUiErrorCode.Unknown,
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                    is AgentStateReadGrantsUiState.Ready -> {
                        if (grantsState.grants.isEmpty()) {
                            RaftText(
                                text =
                                    stringResource(
                                        if (access == StateHistorySectionAccess.Manage) {
                                            Res.string.agent_state_history_empty_manage
                                        } else {
                                            Res.string.agent_state_history_empty
                                        },
                                    ),
                                style = typography.callout,
                                color = colors.foregroundHint,
                                modifier = Modifier.padding(vertical = 4.dp).testTag(AGENT_STATE_HISTORY_EMPTY_TAG),
                            )
                        } else {
                            RaftListRowGroup(Modifier.fillMaxWidth()) {
                                grantsState.grants.forEachIndexed { index, grant ->
                                    StateReadGrantRow(
                                        serverId = serverId,
                                        grant = grant,
                                        readerLabel = agentLabel(grant.reader),
                                        targetLabel = null,
                                        divider = index > 0,
                                        onRevoke = onRequestRevoke,
                                        timeContext = timeContext,
                                    )
                                }
                            }
                        }
                    }
                    AgentStateReadGrantsUiState.Forbidden -> Unit
                }
            }

            StateReadLogSection(
                state = readsState,
                showTarget = false,
                agentLabel = agentLabel,
                onRetry = onRetryReads,
                onLoadMore = onLoadMoreReads,
                uiErrorRoute = PROFILE_STATE_HISTORY_ERROR_ROUTE,
                timeContext = timeContext,
            )
        }
    }
}
