package build.raft.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.agents.AgentStateReadGrantsUiState
import build.raft.app.agents.AgentStateReadLogUiState
import build.raft.app.agents.GrantStateReadDialog
import build.raft.app.agents.RevokeStateReadDialog
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_EMPTY_TAG
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_NEW_TAG
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_RETRY_TAG
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG
import build.raft.app.agents.StateReadGrantRow
import build.raft.app.agents.StateReadLogSection
import build.raft.app.agents.rememberAgentStateHistoryRefusalStrings
import build.raft.app.agents.resolveStateGrantErrorMessage
import build.raft.app.agents.resolveStateHistoryAgentLabel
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
import build.raft.app.data.appendStateReads
import build.raft.app.data.canSeeServerStateHistoryGrants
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
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

private const val ADMIN_STATE_HISTORY_ERROR_ROUTE = "settings_agent_state_history_grants"

/**
 * Native Settings > Administration > "Agent state history" section.
 *
 * Shows every live grant on the server ("reader -> target", "New grant" with two pickers,
 * "Revoke") and the server-wide read log. Restricted to server owners and admins; a 403 on either
 * list hides the section cleanly, and malformed payloads fail only this section with a retry
 * banner. Note: the mobile Settings > Administration route itself currently renders the web
 * Administration page in a standalone Settings WebView (`SettingsAdministrationPage.kt`); this
 * section provides the complete native owner/admin grants and read-log management UI.
 */
@Composable
internal fun AgentStateHistoryGrantsSection(
    serverId: ServerId?,
    serverRole: String?,
    repository: AgentStateHistoryRepository,
    agents: List<StateHistoryAgent>,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
    onOpenAgentProfile: ((String) -> Unit)? = null,
) {
    if (!canSeeServerStateHistoryGrants(serverRole) || serverId == null || serverId.value.isBlank()) {
        return
    }

    val coroutineScope = rememberCoroutineScope()
    var grantsReloadNonce by remember(serverId) { mutableIntStateOf(0) }
    var readsReloadNonce by remember(serverId) { mutableIntStateOf(0) }
    var grantsState by remember(serverId) {
        mutableStateOf<AgentStateReadGrantsUiState>(AgentStateReadGrantsUiState.Loading)
    }
    var readsState by remember(serverId) {
        mutableStateOf<AgentStateReadLogUiState>(AgentStateReadLogUiState.Loading)
    }
    var infoNote by remember(serverId) { mutableStateOf<String?>(null) }
    var grantDialogOpen by remember(serverId) { mutableStateOf(false) }
    var granting by remember(serverId) { mutableStateOf(false) }
    var grantError by remember(serverId) { mutableStateOf<Pair<String, String?>?>(null) }
    var revokeTarget by remember(serverId) { mutableStateOf<AgentStateReadGrant?>(null) }
    var revoking by remember(serverId) { mutableStateOf(false) }
    var revokeError by remember(serverId) { mutableStateOf<Pair<String, String?>?>(null) }

    val refusalStrings = rememberAgentStateHistoryRefusalStrings()
    val alreadyRevokedPairTemplate =
        stringResource(Res.string.agent_state_history_already_revoked_pair, "%1\$s", "%2\$s")
    val loadFailedFallback = stringResource(Res.string.agent_state_history_load_failed)

    val agentsById = remember(agents) { agents.associateBy { it.id } }
    val resolveLabel: (AgentStateReadAgentRef) -> String = { ref -> resolveStateHistoryAgentLabel(ref, agentsById) }

    LaunchedEffect(serverId, grantsReloadNonce, repository) {
        grantsState = AgentStateReadGrantsUiState.Loading
        grantsState =
            when (val result = repository.listGrants(serverId = serverId)) {
                is AgentStateHistoryListResult.Ready -> AgentStateReadGrantsUiState.Ready(result.data)
                AgentStateHistoryListResult.Forbidden -> AgentStateReadGrantsUiState.Forbidden
                is AgentStateHistoryListResult.Failed -> AgentStateReadGrantsUiState.Failed(traceId = result.traceId)
            }
    }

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

    // A 403 on either list (no longer an owner or admin) hides the section cleanly.
    if (grantsState is AgentStateReadGrantsUiState.Forbidden || readsState is AgentStateReadLogUiState.Forbidden) {
        return
    }

    val grants = (grantsState as? AgentStateReadGrantsUiState.Ready)?.grants

    AgentStateHistoryGrantsSectionContent(
        serverId = serverId.value,
        grantsState = grantsState,
        readsState = readsState,
        infoNote = infoNote,
        agentLabel = resolveLabel,
        onDismissInfoNote = { infoNote = null },
        onRetryGrants = { grantsReloadNonce += 1 },
        onRetryReads = { readsReloadNonce += 1 },
        onLoadMoreReads = {
            val ready = readsState as? AgentStateReadLogUiState.Ready ?: return@AgentStateHistoryGrantsSectionContent
            val next = ready.nextBefore ?: return@AgentStateHistoryGrantsSectionContent
            if (ready.loadingMore) return@AgentStateHistoryGrantsSectionContent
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
        onOpenGrantDialog = {
            infoNote = null
            grantError = null
            grantDialogOpen = true
        },
        onRequestRevoke = { grant ->
            revokeError = null
            revokeTarget = grant
        },
        onOpenAgentProfile = onOpenAgentProfile,
        timeContext = timeContext,
        modifier = modifier,
    )

    if (grantDialogOpen && grants != null) {
        GrantStateReadDialog(
            serverId = serverId.value,
            agents = agents,
            grants = grants,
            fixedTarget = null,
            granting = granting,
            errorMessage = grantError?.first,
            errorTraceId = grantError?.second,
            uiErrorRoute = ADMIN_STATE_HISTORY_ERROR_ROUTE,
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
                            repository.createGrant(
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
        val targetLabel = resolveLabel(grant.target)
        RevokeStateReadDialog(
            readerLabel = readerLabel,
            targetLabel = targetLabel,
            revoking = revoking,
            errorMessage = revokeError?.first,
            errorTraceId = revokeError?.second,
            uiErrorRoute = ADMIN_STATE_HISTORY_ERROR_ROUTE,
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
                    when (val result = repository.revokeGrant(serverId = serverId, grantId = grant.id)) {
                        is AgentStateHistoryRevokeResult.Completed -> {
                            revoking = false
                            revokeTarget = null
                            if (result.outcome == AgentStateReadGrantRevokeOutcome.Gone) {
                                infoNote =
                                    alreadyRevokedPairTemplate
                                        .replace("%1\$s", readerLabel)
                                        .replace("%2\$s", targetLabel)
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
 * Pure presentation body for Settings > Administration > "Agent state history".
 */
@Composable
internal fun AgentStateHistoryGrantsSectionContent(
    serverId: String?,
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
    onOpenAgentProfile: ((String) -> Unit)? = null,
    timeContext: RaftTimeContext? = null,
) {
    val readyGrants = (grantsState as? AgentStateReadGrantsUiState.Ready)?.grants
    SettingsFormSection(
        iconName = RaftLucideIconName.History,
        title = stringResource(Res.string.agent_state_history_admin_section),
        loading = grantsState is AgentStateReadGrantsUiState.Loading,
        count = readyGrants?.size,
    ) {
        Column(
            modifier = modifier.fillMaxWidth().testTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG),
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
                        text = stringResource(Res.string.agent_state_history_admin_description),
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foregroundMuted,
                        modifier = Modifier.weight(1f),
                    )
                    RaftButton(
                        text = stringResource(Res.string.agent_state_history_new_grant),
                        onClick = onOpenGrantDialog,
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Md,
                        enabled = readyGrants != null,
                        modifier = Modifier.testTag(SETTINGS_STATE_HISTORY_GRANTS_NEW_TAG),
                    )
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
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            RaftSpinner()
                        }
                    }
                    is AgentStateReadGrantsUiState.Failed -> {
                        RaftBanner(
                            description = AnnotatedString(stringResource(Res.string.agent_state_history_load_failed)),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Md,
                            action = {
                                RaftButton(
                                    text = stringResource(Res.string.agent_state_history_retry),
                                    onClick = onRetryGrants,
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    modifier = Modifier.testTag(SETTINGS_STATE_HISTORY_GRANTS_RETRY_TAG),
                                )
                            },
                            content =
                                if (!grantsState.traceId.isNullOrBlank()) {
                                    {
                                        RaftTraceIdNote(
                                            traceId = grantsState.traceId,
                                            uiErrorSurface = MobileUiErrorSurface.ScreenError,
                                            uiErrorRoute = ADMIN_STATE_HISTORY_ERROR_ROUTE,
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
                                text = stringResource(Res.string.agent_state_history_admin_empty),
                                style = RaftTheme.typography.callout,
                                color = RaftTheme.colors.foregroundHint,
                                modifier = Modifier.padding(vertical = 6.dp).testTag(SETTINGS_STATE_HISTORY_GRANTS_EMPTY_TAG),
                            )
                        } else {
                            RaftListRowGroup(Modifier.fillMaxWidth()) {
                                grantsState.grants.forEachIndexed { index, grant ->
                                    StateReadGrantRow(
                                        serverId = serverId,
                                        grant = grant,
                                        readerLabel = agentLabel(grant.reader),
                                        targetLabel = agentLabel(grant.target),
                                        divider = index > 0,
                                        onRevoke = onRequestRevoke,
                                        timeContext = timeContext,
                                        onClickTarget =
                                            onOpenAgentProfile?.let { open ->
                                                { open(grant.target.id) }
                                            },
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
                showTarget = true,
                agentLabel = agentLabel,
                onRetry = onRetryReads,
                onLoadMore = onLoadMoreReads,
                uiErrorRoute = ADMIN_STATE_HISTORY_ERROR_ROUTE,
                timeContext = timeContext,
            )
        }
    }
}
