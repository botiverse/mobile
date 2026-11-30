package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.DataResult
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAgentAccountBlock
import build.raft.app.data.McpAgentAccountChoice
import build.raft.app.data.McpAgentAccountStep
import build.raft.app.data.McpAgentAppRowState
import build.raft.app.data.McpAgentAppView
import build.raft.app.data.McpAgentGrantKind
import build.raft.app.data.McpAppErrorCode
import build.raft.app.data.McpConnectionAuthKind
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpConnectionStatus
import build.raft.app.data.McpCurrentAccountSummary
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.McpOAuthSignInIntent
import build.raft.app.data.McpOAuthStartRequest
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.RaftManagedMcpConnectApiClient
import build.raft.app.data.ScreenError
import build.raft.app.data.mcpAgentAccountAfterSignIn
import build.raft.app.data.mcpAgentAccountBlock
import build.raft.app.data.mcpAgentAccountModel
import build.raft.app.data.mcpAgentAccountSteps
import build.raft.app.data.mcpAgentLegacyConnectionInitialChoice
import build.raft.app.data.mcpAppErrorCode
import build.raft.app.data.mcpOAuthProviderError
import build.raft.app.data.rowState
import build.raft.app.data.runMcpAgentAccountSteps
import build.raft.app.get
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.app.shell.rememberRaftLinkOpensInRaft
import build.raft.app.thread.MCP_OAUTH_POLL_INTERVAL_MILLIS
import build.raft.app.thread.MCP_OAUTH_POLL_TIMEOUT_MILLIS
import build.raft.app.traceId
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Managed MCP App rows and account/connection picker inside the Agent profile's Apps tab
 * (RFC 087 W6, `#wg-mobile-sync:#239`, parity with `botiverse/slock` `#16234`, `#16240`, `#16243`:
 * `AgentMcpAppRow.tsx`, `McpAgentConnectionDrawer.tsx`, `McpAgentAccountPanel.tsx`).
 */

internal fun membersAgentMcpRowTag(appId: String): String = "agent-mcp-app-row-$appId"

internal fun membersAgentMcpSubtitleTag(appId: String): String = "agent-mcp-app-subtitle-$appId"

internal fun membersAgentMcpBehaviorTag(appId: String): String = "agent-mcp-app-behavior-$appId"

internal fun membersAgentMcpRevokeTag(appId: String): String = "agent-mcp-app-revoke-$appId"

internal fun membersAgentMcpChangeTag(appId: String): String = "agent-mcp-app-change-$appId"

internal const val MembersAgentMcpDialogCurrentTag: String = "mcp-agent-account-current"
internal const val MembersAgentMcpDialogErrorTag: String = "mcp-agent-connection-error"
internal const val MembersAgentMcpDialogCannotEnableTag: String = "mcp-agent-account-cannot-enable"
internal const val MembersAgentMcpDialogOwnerOnlyTag: String = "mcp-agent-account-owner-only"
internal const val MembersAgentMcpDialogNoPersonalTag: String = "mcp-agent-account-no-personal"
internal const val MembersAgentMcpDialogAdminsPinTag: String = "mcp-agent-account-admins-pin"
internal const val MembersAgentMcpDialogOAuthWaitingTag: String = "mcp-agent-oauth-waiting"
internal const val MembersAgentMcpDialogSaveTag: String = "mcp-agent-connection-save"
internal const val MembersAgentMcpDialogCancelTag: String = "mcp-agent-connection-cancel"

internal fun membersAgentMcpChoiceTag(key: String): String = "mcp-agent-account-$key"

internal fun membersAgentMcpReasonTag(key: String): String = "mcp-agent-account-reason-$key"

/** Collaborator backing MCP App list, revoke/restore, and account/connection drawer writes. */
internal interface MembersAgentMcpAppsHost {
    val viewerUserId: String?

    suspend fun loadAgentMcpApps(agentId: MemberId): DataResult<List<McpAgentAppView>>

    suspend fun setMcpAppEnabled(agentId: MemberId, appId: String, enabled: Boolean): DataResult<Unit>

    suspend fun loadConnectionAuthorization(appId: String, agentId: MemberId): DataResult<McpConnectionAuthorizationView>

    suspend fun runAccountSteps(appId: String, agentId: MemberId, steps: List<McpAgentAccountStep>): DataResult<Unit>

    suspend fun startNewOAuth(
        appId: String,
        agentId: MemberId,
        kind: McpAccountKind,
        connectionName: String,
    ): DataResult<McpOAuthStartResult>

    suspend fun pollOAuthAttempt(attemptId: String): DataResult<McpOAuthAttemptResult>

    fun openAuthorizationUrl(url: String)

    fun showRevokedUndoToast(message: String, undoLabel: String, onUndo: () -> Unit)
}

internal class ProductionMembersAgentMcpAppsHost(
    private val apiClient: RaftManagedMcpConnectApiClient,
    override val viewerUserId: String?,
    private val serverIdOverride: ServerId? = null,
    private val onOpenUrl: (String) -> Unit,
    private val onShowUndoToast: (message: String, undoLabel: String, onUndo: () -> Unit) -> Unit,
) : MembersAgentMcpAppsHost {
    override suspend fun loadAgentMcpApps(agentId: MemberId): DataResult<List<McpAgentAppView>> =
        apiClient.getAgentMcpApps(agentId.value, serverIdOverride = serverIdOverride)

    override suspend fun setMcpAppEnabled(agentId: MemberId, appId: String, enabled: Boolean): DataResult<Unit> =
        apiClient.updateAgentAssignment(
            appId = appId,
            agentId = agentId.value,
            includeConnectionId = false,
            enabled = enabled,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun loadConnectionAuthorization(appId: String, agentId: MemberId): DataResult<McpConnectionAuthorizationView> =
        apiClient.getConnectionAuthorization(appId = appId, agentId = agentId.value, serverIdOverride = serverIdOverride)

    override suspend fun runAccountSteps(
        appId: String,
        agentId: MemberId,
        steps: List<McpAgentAccountStep>,
    ): DataResult<Unit> =
        runMcpAgentAccountSteps(
            apiClient = apiClient,
            appId = appId,
            agentId = agentId.value,
            steps = steps,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun startNewOAuth(
        appId: String,
        agentId: MemberId,
        kind: McpAccountKind,
        connectionName: String,
    ): DataResult<McpOAuthStartResult> =
        apiClient.startConnectionOAuth(
            appId = appId,
            request =
                McpOAuthStartRequest(
                    kind = kind,
                    name = connectionName,
                    makeDefault = false,
                    intent = McpOAuthSignInIntent(agentIds = listOf(agentId.value)),
                ),
            serverIdOverride = serverIdOverride,
        )

    override suspend fun pollOAuthAttempt(attemptId: String): DataResult<McpOAuthAttemptResult> =
        apiClient.pollOAuthAttempt(attemptId = attemptId, serverIdOverride = serverIdOverride)

    override fun openAuthorizationUrl(url: String) = onOpenUrl(url)

    override fun showRevokedUndoToast(message: String, undoLabel: String, onUndo: () -> Unit) =
        onShowUndoToast(message, undoLabel, onUndo)
}

/**
 * One MCP App row inside the Agent profile's Apps section (mirror of web `AgentMcpAppRow.tsx`,
 * slock `#16240`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MembersAgentMcpAppRow(
    app: McpAgentAppView,
    viewerUserId: String?,
    canManage: Boolean,
    timeContext: RaftTimeContext,
    onOpenUrl: (String) -> Unit,
    onChange: (McpAgentAppView) -> Unit,
    onRevoke: (McpAgentAppView) -> Unit,
    revoking: Boolean = false,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val connection = app.effectiveConnection()
    val state = connection.rowState()
    val grant = app.effectiveGrant()
    val homepageUrl = app.homepageUrl?.takeIf { it.isNotBlank() }

    val grantSourceRes =
        when (grant) {
            McpAgentGrantKind.Automatic -> Res.string.member_app_grant_source_app_request
            McpAgentGrantKind.Person -> Res.string.member_app_grant_source_person
            McpAgentGrantKind.Revoked,
            McpAgentGrantKind.NotGranted,
            -> null
        }

    val statusText =
        when (state) {
            McpAgentAppRowState.Default,
            McpAgentAppRowState.Pinned,
            -> stringResource(Res.string.member_label_active)
            McpAgentAppRowState.NoConnection -> stringResource(Res.string.member_mcp_status_no_connection)
            McpAgentAppRowState.LoginRequired -> stringResource(Res.string.thread_action_card_mcp_status_needs_auth)
            McpAgentAppRowState.AuthorizationExpired -> stringResource(Res.string.thread_action_card_mcp_status_expired)
            McpAgentAppRowState.Disabled -> stringResource(Res.string.member_mcp_status_disabled)
            McpAgentAppRowState.Off -> stringResource(Res.string.member_mcp_status_off)
        }
    val statusVariant =
        when (state) {
            McpAgentAppRowState.Default,
            McpAgentAppRowState.Pinned,
            -> RaftBadgeVariant.Success
            McpAgentAppRowState.NoConnection,
            McpAgentAppRowState.LoginRequired,
            McpAgentAppRowState.AuthorizationExpired,
            -> RaftBadgeVariant.Warning
            McpAgentAppRowState.Disabled,
            McpAgentAppRowState.Off,
            -> RaftBadgeVariant.Muted
        }

    // RFC 087 (`mcp_personal_accounts` ON): `account` carries `connectionId` ONLY for a manager or
    // the personal account's owner; observers get only whose account it is, never its connection name.
    val account = connection.account
    val accountLine =
        when {
            account == null -> null
            account.connectionId != null -> mcpAgentAccountLineText(account, viewerUserId)
            else -> mcpAgentAccountWhoText(account, viewerUserId)
        }
    val connectionName = connection.connectionName
    val connectionLine =
        when {
            app.authKind == McpConnectionAuthKind.None ->
                stringResource(Res.string.member_mcp_row_no_connection_needed)
            accountLine != null -> accountLine
            connection.connectionMissing ->
                stringResource(Res.string.member_mcp_row_no_connection)
            connection.mode == build.raft.app.data.McpAgentConnectionMode.Pinned ->
                if (connectionName != null) {
                    stringResource(Res.string.member_mcp_row_pinned_named, connectionName)
                } else {
                    stringResource(Res.string.member_mcp_row_pinned)
                }
            else ->
                if (connectionName != null) {
                    stringResource(Res.string.member_mcp_row_uses_default_named, connectionName)
                } else {
                    stringResource(Res.string.member_mcp_row_uses_default)
                }
        }

    val toolsText =
        if (app.toolCount == 1) {
            stringResource(Res.string.member_mcp_row_tools_one, app.toolCount)
        } else {
            stringResource(Res.string.member_mcp_row_tools_other, app.toolCount)
        }
    val lastUsedText =
        app.lastInvokedAt?.let {
            stringResource(Res.string.member_mcp_row_last_used, it.membersReminderShortDateTime(timeContext))
        }
    val showSharedBehaviorHint =
        app.authKind != McpConnectionAuthKind.None &&
            connection.mode != build.raft.app.data.McpAgentConnectionMode.Off &&
            account?.kind != McpAccountKind.Personal

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag(membersAgentMcpRowTag(app.id)),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RaftText(
                    text = app.name,
                    style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                grantSourceRes?.let { res ->
                    RaftText(
                        text = stringResource(res),
                        style = typography.caption,
                        color = colors.foregroundHint,
                    )
                }
            }
            RaftBadge(
                text = statusText,
                appearance = RaftBadgeAppearance.Soft,
                variant = statusVariant,
                icon =
                    if (statusVariant == RaftBadgeVariant.Success) {
                        { RaftStatusDot(presence = RaftPresence.Online) }
                    } else {
                        null
                    },
            )
        }

        app.description?.takeIf { it.isNotBlank() }?.let { desc ->
            RaftText(text = desc, style = typography.callout, color = colors.foregroundMuted)
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RaftText(
                text = connectionLine,
                style = typography.caption,
                color = colors.foregroundHint,
                modifier = Modifier.testTag(membersAgentMcpSubtitleTag(app.id)),
            )
            RaftText(text = toolsText, style = typography.caption, color = colors.foregroundHint)
            lastUsedText?.let { text ->
                RaftText(text = text, style = typography.caption, color = colors.foregroundHint)
            }
        }

        if (showSharedBehaviorHint) {
            val hintRes =
                when {
                    connection.connectionMissing -> Res.string.member_mcp_hint_no_connection
                    connection.mode == build.raft.app.data.McpAgentConnectionMode.Pinned -> Res.string.member_mcp_hint_pinned
                    else -> Res.string.member_mcp_hint_follows_default
                }
            RaftText(
                text = stringResource(hintRes),
                style = typography.caption,
                color = colors.foregroundMuted,
                modifier = Modifier.testTag(membersAgentMcpBehaviorTag(app.id)),
            )
        }

        if (canManage || homepageUrl != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            ) {
                if (canManage) {
                    RaftButton(
                        text = stringResource(Res.string.member_app_revoke),
                        onClick = { onRevoke(app) },
                        modifier = Modifier.testTag(membersAgentMcpRevokeTag(app.id)),
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        enabled = !revoking,
                        loading = revoking,
                    )
                }
                if (canManage && app.authKind != McpConnectionAuthKind.None) {
                    val changeDesc = stringResource(Res.string.member_mcp_row_change_label, app.name)
                    RaftButton(
                        text = stringResource(Res.string.member_mcp_row_change),
                        onClick = { onChange(app) },
                        modifier =
                            Modifier
                                .testTag(membersAgentMcpChangeTag(app.id))
                                .semantics { contentDescription = changeDesc },
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        enabled = !revoking,
                    )
                }
                if (homepageUrl != null) {
                    val leavesRaft = !rememberRaftLinkOpensInRaft(homepageUrl)
                    RaftButton(
                        text = stringResource(Res.string.member_action_view_service),
                        onClick = { onOpenUrl(homepageUrl) },
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        trailingIcon =
                            if (leavesRaft) {
                                { RaftContentLucideIcon(RaftLucideIconName.ArrowUpRight, size = 14.dp) }
                            } else {
                                null
                            },
                    )
                }
            }
        }
    }
}

private sealed interface McpDrawerLoadState {
    data object Loading : McpDrawerLoadState
    data class Failed(val message: String?, val traceId: String?) : McpDrawerLoadState
    data class Loaded(val view: McpConnectionAuthorizationView) : McpDrawerLoadState
}

private data class McpDrawerWaitingSession(
    val attemptId: String,
    val authorizationUrl: String,
    val kind: McpAccountKind,
)

internal sealed interface McpDrawerActionError {
    data object SignInFailed : McpDrawerActionError
    data object SignInExpired : McpDrawerActionError
    data class FromPermission(val serverMessage: String?, val traceId: String?) : McpDrawerActionError
    data class FromError(val error: ScreenError) : McpDrawerActionError
}

/**
 * Dialog choosing which account/connection an Agent uses for an MCP App (mirror of web
 * `McpAgentConnectionDrawer.tsx` + `McpAgentAccountPanel.tsx`, slock `#16234`, `#16240`, `#16243`).
 */
@Composable
internal fun MembersAgentMcpConnectionDialog(
    agentId: MemberId,
    agentDisplayName: String?,
    app: McpAgentAppView,
    host: MembersAgentMcpAppsHost,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val effectiveAgentName =
        agentDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: stringResource(Res.string.member_mcp_accounts_this_agent)
    val isOff = app.effectiveConnection().mode == build.raft.app.data.McpAgentConnectionMode.Off

    var loadState by remember(agentId, app.id) { mutableStateOf<McpDrawerLoadState>(McpDrawerLoadState.Loading) }
    val loadFailedFallback = stringResource(Res.string.member_mcp_drawer_load_failed)

    LaunchedEffect(agentId, app.id) {
        loadState = McpDrawerLoadState.Loading
        loadState =
            when (val res = host.loadConnectionAuthorization(app.id, agentId)) {
                is DataResult.Content -> McpDrawerLoadState.Loaded(res.data)
                is DataResult.Error -> McpDrawerLoadState.Failed(res.error.serverMessage ?: loadFailedFallback, res.error.traceId)
                is DataResult.NoPermission -> McpDrawerLoadState.Failed(res.blocker.serverMessage ?: loadFailedFallback, res.blocker.traceId)
                is DataResult.Empty -> McpDrawerLoadState.Failed(loadFailedFallback, null)
            }
    }

    val loadedView = (loadState as? McpDrawerLoadState.Loaded)?.view
    val accountsMode = loadedView?.options != null
    val title =
        if (accountsMode) {
            stringResource(Res.string.member_mcp_accounts_title, app.name, effectiveAgentName)
        } else {
            stringResource(Res.string.member_mcp_drawer_title_legacy, app.name)
        }

    when (val state = loadState) {
        McpDrawerLoadState.Loading -> {
            RaftDialog(
                onDismissRequest = onDismiss,
                title = title,
                size = RaftDialogSize.Md,
                closeLabel = stringResource(Res.string.common_close),
                footer = {
                    RaftButton(
                        text = stringResource(Res.string.common_cancel),
                        onClick = onDismiss,
                        modifier = Modifier.testTag(MembersAgentMcpDialogCancelTag),
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Lg,
                    )
                },
            ) {
                RaftText(
                    text = stringResource(Res.string.common_loading),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundHint,
                )
            }
        }
        is McpDrawerLoadState.Failed -> {
            RaftDialog(
                onDismissRequest = onDismiss,
                title = title,
                size = RaftDialogSize.Md,
                closeLabel = stringResource(Res.string.common_close),
                footer = {
                    RaftButton(
                        text = stringResource(Res.string.common_close),
                        onClick = onDismiss,
                        modifier = Modifier.testTag(MembersAgentMcpDialogCancelTag),
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Lg,
                    )
                },
            ) {
                RaftBanner(
                    description = state.message ?: loadFailedFallback,
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(MembersAgentMcpDialogErrorTag),
                )
                RaftTraceIdNote(state.traceId)
            }
        }
        is McpDrawerLoadState.Loaded -> {
            if (state.view.options != null) {
                MembersAgentMcpAccountPanelDialog(
                    title = title,
                    agentId = agentId,
                    agentName = effectiveAgentName,
                    app = app,
                    view = state.view,
                    isOff = isOff,
                    host = host,
                    onDismiss = onDismiss,
                    onSaved = onSaved,
                    onReload = {
                        when (val fresh = host.loadConnectionAuthorization(app.id, agentId)) {
                            is DataResult.Content -> loadState = McpDrawerLoadState.Loaded(fresh.data)
                            else -> Unit
                        }
                    },
                )
            } else {
                MembersAgentMcpLegacyDrawerDialog(
                    title = title,
                    agentId = agentId,
                    app = app,
                    view = state.view,
                    isOff = isOff,
                    host = host,
                    onDismiss = onDismiss,
                    onSaved = onSaved,
                )
            }
        }
    }
}

@Composable
private fun MembersAgentMcpAccountPanelDialog(
    title: String,
    agentId: MemberId,
    agentName: String,
    app: McpAgentAppView,
    view: McpConnectionAuthorizationView,
    isOff: Boolean,
    host: MembersAgentMcpAppsHost,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    onReload: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentHost by rememberUpdatedState(host)
    val currentOnSaved by rememberUpdatedState(onSaved)
    val currentOnReload by rememberUpdatedState(onReload)
    val viewerUserId = host.viewerUserId

    val model = remember(view, agentId, viewerUserId, isOff) {
        mcpAgentAccountModel(view = view, agentId = agentId.value, viewerUserId = viewerUserId, isOff = isOff)
    }
    var pickedKey by remember(agentId, app.id, view) { mutableStateOf<String?>(null) }
    var saving by remember(agentId, app.id) { mutableStateOf(false) }
    var startingOAuth by remember(agentId, app.id) { mutableStateOf(false) }
    var waitingSession by remember(agentId, app.id) { mutableStateOf<McpDrawerWaitingSession?>(null) }
    var actionError by remember(agentId, app.id) { mutableStateOf<McpDrawerActionError?>(null) }

    val selectedKey = pickedKey ?: model.initial
    val selected = model.choices.firstOrNull { it.key == selectedKey }
    val selectedBlock = selected?.let { mcpAgentAccountBlock(it, model, view, isOff) }
    val selectedSteps =
        remember(selected, model, isOff) {
            if (selected != null && selected !is McpAgentAccountChoice.New) {
                mcpAgentAccountSteps(selected, model, isOff)
            } else {
                emptyList()
            }
        }
    val canSave =
        selected != null &&
            selected.key != model.initial &&
            selectedBlock == null &&
            (selected is McpAgentAccountChoice.New || selectedSteps.isNotEmpty())
    val busy = saving || startingOAuth || waitingSession != null

    // Poll OAuth attempt until connected, failed, expired, or dialog dismissed (cancellation stops polling).
    val activeWaiting = waitingSession
    LaunchedEffect(activeWaiting?.attemptId) {
        val waiting = activeWaiting ?: return@LaunchedEffect
        var elapsed = 0L
        while (elapsed < MCP_OAUTH_POLL_TIMEOUT_MILLIS) {
            delay(MCP_OAUTH_POLL_INTERVAL_MILLIS)
            elapsed += MCP_OAUTH_POLL_INTERVAL_MILLIS
            when (val poll = currentHost.pollOAuthAttempt(waiting.attemptId)) {
                is DataResult.Content -> {
                    when (poll.data.status) {
                        McpOAuthAttemptStatus.Pending -> Unit
                        McpOAuthAttemptStatus.Connected -> {
                            waitingSession = null
                            saving = true
                            val followUp = mcpAgentAccountAfterSignIn(waiting.kind, model, isOff)
                            val followUpResult =
                                if (followUp.isEmpty()) {
                                    DataResult.Content(Unit)
                                } else {
                                    currentHost.runAccountSteps(app.id, agentId, followUp)
                                }
                            saving = false
                            when (followUpResult) {
                                is DataResult.Content -> currentOnSaved()
                                is DataResult.Error -> {
                                    pickedKey = null
                                    currentOnReload()
                                    actionError = McpDrawerActionError.FromError(followUpResult.error)
                                }
                                is DataResult.NoPermission -> {
                                    pickedKey = null
                                    currentOnReload()
                                    actionError =
                                        McpDrawerActionError.FromPermission(
                                            followUpResult.blocker.serverMessage,
                                            followUpResult.blocker.traceId,
                                        )
                                }
                                is DataResult.Empty -> {
                                    pickedKey = null
                                    currentOnReload()
                                    actionError = McpDrawerActionError.SignInFailed
                                }
                            }
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Expired -> {
                            waitingSession = null
                            actionError = McpDrawerActionError.SignInExpired
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Failed -> {
                            waitingSession = null
                            actionError = McpDrawerActionError.SignInFailed
                            return@LaunchedEffect
                        }
                    }
                }
                is DataResult.Error,
                is DataResult.NoPermission,
                is DataResult.Empty,
                -> Unit
            }
        }
        waitingSession = null
        actionError = McpDrawerActionError.SignInExpired
    }

    val unnamed = stringResource(Res.string.thread_action_card_mcp_connection_unnamed)
    val account = view.account
    val ownerName =
        if (account?.kind == McpAccountKind.Personal) {
            mcpAgentAccountOwnerNameText(account)
        } else {
            ""
        }
    val ownerNamed = account?.kind == McpAccountKind.Personal && !account.ownerDisplayName.isNullOrBlank()
    val usesIt = stringResource(Res.string.thread_action_card_mcp_accounts_agent_uses_it, agentName)
    val noPersonal =
        !model.otherPersonalCurrent &&
            model.ownCurrent == null &&
            (view.options?.personal?.connections?.isEmpty() != false) &&
            view.options?.personal?.canConnectPersonal != true

    val saveButtonLabel =
        when {
            selected is McpAgentAccountChoice.New ->
                stringResource(Res.string.thread_action_card_mcp_accounts_sign_in, app.name)
            saving -> stringResource(Res.string.member_mcp_drawer_saving)
            else -> stringResource(Res.string.member_mcp_drawer_save)
        }

    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        size = RaftDialogSize.Md,
        dismissOnClickOutside = !busy,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                modifier = Modifier.testTag(MembersAgentMcpDialogCancelTag),
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = saveButtonLabel,
                onClick = {
                    val active = selected ?: return@RaftButton
                    if (!canSave || busy) return@RaftButton
                    actionError = null
                    when (active) {
                        is McpAgentAccountChoice.New -> {
                            startingOAuth = true
                            scope.launch {
                                val started =
                                    currentHost.startNewOAuth(
                                        appId = app.id,
                                        agentId = agentId,
                                        kind = active.kind,
                                        connectionName = app.name.ifBlank { unnamed },
                                    )
                                startingOAuth = false
                                when (started) {
                                    is DataResult.Content -> {
                                        waitingSession =
                                            McpDrawerWaitingSession(
                                                attemptId = started.data.attemptId,
                                                authorizationUrl = started.data.authorizationUrl,
                                                kind = active.kind,
                                            )
                                        currentHost.openAuthorizationUrl(started.data.authorizationUrl)
                                    }
                                    is DataResult.Error -> actionError = McpDrawerActionError.FromError(started.error)
                                    is DataResult.NoPermission ->
                                        actionError =
                                            McpDrawerActionError.FromPermission(
                                                started.blocker.serverMessage,
                                                started.blocker.traceId,
                                            )
                                    is DataResult.Empty -> actionError = McpDrawerActionError.SignInFailed
                                }
                            }
                        }
                        else -> {
                            saving = true
                            scope.launch {
                                val result = currentHost.runAccountSteps(app.id, agentId, selectedSteps)
                                saving = false
                                when (result) {
                                    is DataResult.Content -> currentOnSaved()
                                    is DataResult.Error -> actionError = McpDrawerActionError.FromError(result.error)
                                    is DataResult.NoPermission ->
                                        actionError =
                                            McpDrawerActionError.FromPermission(
                                                result.blocker.serverMessage,
                                                result.blocker.traceId,
                                            )
                                    is DataResult.Empty ->
                                        actionError = McpDrawerActionError.FromError(ScreenError(code = "mcp_save_empty"))
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.testTag(MembersAgentMcpDialogSaveTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = canSave && !busy,
                loading = saving || startingOAuth,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            actionError?.let { err ->
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftBanner(
                        description = mcpDrawerErrorText(err),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(MembersAgentMcpDialogErrorTag),
                    )
                    val traceId =
                        when (err) {
                            is McpDrawerActionError.FromError -> err.error.traceId
                            is McpDrawerActionError.FromPermission -> err.traceId
                            McpDrawerActionError.SignInFailed,
                            McpDrawerActionError.SignInExpired,
                            -> null
                        }
                    RaftTraceIdNote(traceId)
                }
            }

            if (isOff && !model.canEnable) {
                RaftBanner(
                    description = stringResource(Res.string.member_mcp_accounts_cannot_enable, app.name, agentName),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(MembersAgentMcpDialogCannotEnableTag),
                )
            } else {
                val currentLine =
                    if (isOff) {
                        stringResource(Res.string.member_mcp_accounts_off, app.name, agentName)
                    } else {
                        stringResource(
                            Res.string.member_mcp_accounts_uses_now,
                            mcpAgentAccountLineText(account, viewerUserId),
                        )
                    }
                RaftText(
                    text = currentLine,
                    style = RaftTheme.typography.subhead,
                    color = RaftTheme.colors.foreground,
                    modifier = Modifier.testTag(MembersAgentMcpDialogCurrentTag),
                )
            }

            RaftRadioGroup(Modifier.fillMaxWidth()) {
                for (choice in model.choices) {
                    val (rowTitle, rowDetail) =
                        mcpAgentChoiceText(
                            choice = choice,
                            view = view,
                            appName = app.name,
                            agentName = agentName,
                            viewerUserId = viewerUserId,
                            ownerName = ownerName,
                            usesIt = usesIt,
                            unnamed = unnamed,
                            isOff = isOff,
                        )
                    val block = mcpAgentAccountBlock(choice, model, view, isOff)
                    val disabled = busy || choice is McpAgentAccountChoice.Current || block != null
                    val reasonText =
                        block?.let {
                            mcpAgentBlockText(
                                block = it,
                                ownerNamed = ownerNamed,
                                ownerName = ownerName,
                                agentName = agentName,
                            )
                        }?.takeIf { it.isNotEmpty() }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        RaftRadioRow(
                            label = rowTitle,
                            description = rowDetail.ifEmpty { null },
                            selected = choice.key == selectedKey,
                            enabled = !disabled,
                            onClick = {
                                pickedKey = choice.key
                                actionError = null
                            },
                            modifier = Modifier.testTag(membersAgentMcpChoiceTag(choice.key)),
                        )
                        if (reasonText != null) {
                            RaftText(
                                text = reasonText,
                                style = RaftTheme.typography.caption,
                                color = RaftTheme.colors.foregroundMuted,
                                modifier =
                                    Modifier
                                        .padding(start = 36.dp, bottom = 4.dp)
                                        .testTag(membersAgentMcpReasonTag(choice.key)),
                            )
                        }
                    }
                }
            }

            if (model.otherPersonalCurrent) {
                RaftText(
                    text = stringResource(Res.string.member_mcp_accounts_owner_only),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                    modifier = Modifier.testTag(MembersAgentMcpDialogOwnerOnlyTag),
                )
            }
            if (noPersonal) {
                val res =
                    if (view.app?.authKind == McpConnectionAuthKind.OAuth) {
                        Res.string.member_mcp_accounts_no_personal_oauth
                    } else {
                        Res.string.member_mcp_accounts_no_personal
                    }
                RaftText(
                    text = stringResource(res, agentName, app.name),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                    modifier = Modifier.testTag(MembersAgentMcpDialogNoPersonalTag),
                )
            }
            if (!model.canPin) {
                RaftText(
                    text = stringResource(Res.string.member_mcp_accounts_admins_pin, agentName),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                    modifier = Modifier.testTag(MembersAgentMcpDialogAdminsPinTag),
                )
            } else if (view.app?.authKind == McpConnectionAuthKind.Headers) {
                RaftText(
                    text = stringResource(Res.string.thread_action_card_mcp_headers_elsewhere),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }

            if (activeWaiting != null) {
                RaftBanner(
                    description = stringResource(Res.string.thread_action_card_mcp_oauth_waiting),
                    status = RaftBannerStatus.Info,
                    size = RaftBannerSize.Sm,
                    pending = true,
                    modifier = Modifier.testTag(MembersAgentMcpDialogOAuthWaitingTag),
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_mcp_oauth_cancel_sign_in),
                            onClick = {
                                waitingSession = null
                                actionError = null
                            },
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Md,
                        )
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_mcp_oauth_open_sign_in_page),
                            onClick = { currentHost.openAuthorizationUrl(activeWaiting.authorizationUrl) },
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    },
                )
            }
        }
    }
}

/** Legacy (flag `mcp_personal_accounts` OFF) connection chooser mirroring `McpAgentConnectionDrawer.tsx`. */
@Composable
private fun MembersAgentMcpLegacyDrawerDialog(
    title: String,
    agentId: MemberId,
    app: McpAgentAppView,
    view: McpConnectionAuthorizationView,
    isOff: Boolean,
    host: MembersAgentMcpAppsHost,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val unnamed = stringResource(Res.string.thread_action_card_mcp_connection_unnamed)
    val initialKey = remember(view, app.authKind, isOff) {
        mcpAgentLegacyConnectionInitialChoice(view = view, authKind = app.authKind, isOff = isOff)
    }
    var pickedKey by remember(agentId, app.id, view) { mutableStateOf<String?>(null) }
    var saving by remember(agentId, app.id) { mutableStateOf(false) }
    var actionError by remember(agentId, app.id) { mutableStateOf<McpDrawerActionError?>(null) }

    val selectedKey = pickedKey ?: initialKey
    val defaultCandidate = view.candidates.firstOrNull { it.isServerDefault }
    val hasServerDefault = defaultCandidate != null
    val canSave = selectedKey != null && (isOff || selectedKey != initialKey)

    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        size = RaftDialogSize.Md,
        dismissOnClickOutside = !saving,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                modifier = Modifier.testTag(MembersAgentMcpDialogCancelTag),
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !saving,
            )
            RaftButton(
                text = stringResource(if (saving) Res.string.member_mcp_drawer_saving else Res.string.member_mcp_drawer_save),
                onClick = {
                    val active = selectedKey ?: return@RaftButton
                    if (!canSave || saving) return@RaftButton
                    actionError = null
                    saving = true
                    val step =
                        if (active == McpAgentAccountChoice.KEY_DEFAULT) {
                            McpAgentAccountStep.Assignment(
                                includeConnectionId = true,
                                connectionId = null,
                                enabled = if (isOff) true else null,
                            )
                        } else {
                            McpAgentAccountStep.Assignment(
                                includeConnectionId = true,
                                connectionId = active.removePrefix(McpAgentAccountChoice.PIN_PREFIX),
                                enabled = if (isOff) true else null,
                            )
                        }
                    scope.launch {
                        val res = host.runAccountSteps(app.id, agentId, listOf(step))
                        saving = false
                        when (res) {
                            is DataResult.Content -> onSaved()
                            is DataResult.Error -> actionError = McpDrawerActionError.FromError(res.error)
                            is DataResult.NoPermission ->
                                actionError = McpDrawerActionError.FromPermission(res.blocker.serverMessage, res.blocker.traceId)
                            is DataResult.Empty ->
                                actionError = McpDrawerActionError.FromError(ScreenError(code = "mcp_save_empty"))
                        }
                    }
                },
                modifier = Modifier.testTag(MembersAgentMcpDialogSaveTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = canSave && !saving,
                loading = saving,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            actionError?.let { err ->
                RaftBanner(
                    description = mcpDrawerErrorText(err),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(MembersAgentMcpDialogErrorTag),
                )
            }
            if (app.effectiveConnection().connectionMissing) {
                RaftBanner(
                    description = stringResource(Res.string.member_mcp_drawer_dead_pin),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                )
            }
            RaftRadioGroup(Modifier.fillMaxWidth()) {
                val defaultDesc =
                    if (defaultCandidate != null) {
                        stringResource(
                            Res.string.member_mcp_drawer_default_named,
                            defaultCandidate.name?.trim()?.takeIf { it.isNotEmpty() } ?: unnamed,
                        )
                    } else {
                        stringResource(Res.string.member_mcp_drawer_default_none)
                    }
                RaftRadioRow(
                    label = stringResource(Res.string.member_mcp_drawer_default),
                    description = defaultDesc,
                    selected = selectedKey == McpAgentAccountChoice.KEY_DEFAULT,
                    enabled = !saving && hasServerDefault,
                    onClick = {
                        pickedKey = McpAgentAccountChoice.KEY_DEFAULT
                        actionError = null
                    },
                    modifier = Modifier.testTag(membersAgentMcpChoiceTag(McpAgentAccountChoice.KEY_DEFAULT)),
                )
                for (candidate in view.candidates) {
                    val key = "${McpAgentAccountChoice.PIN_PREFIX}${candidate.connectionId}"
                    val statusDesc =
                        if (candidate.status != McpConnectionStatus.Ready) {
                            mcpDrawerConnectionStatusLabel(candidate.status)
                        } else {
                            null
                        }
                    val enabled = !saving && (candidate.status == McpConnectionStatus.Ready || key == initialKey)
                    RaftRadioRow(
                        label = candidate.name?.trim()?.takeIf { it.isNotEmpty() } ?: unnamed,
                        description = statusDesc,
                        selected = selectedKey == key,
                        enabled = enabled,
                        onClick = {
                            pickedKey = key
                            actionError = null
                        },
                        modifier = Modifier.testTag(membersAgentMcpChoiceTag(key)),
                    )
                }
            }
            if (view.candidates.isEmpty()) {
                RaftText(
                    text = stringResource(Res.string.member_mcp_drawer_pin_none),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }
        }
    }
}

@Composable
internal fun mcpAgentAccountOwnerNameText(account: McpCurrentAccountSummary): String =
    account.ownerDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(
            if (account.ownerDeparted) {
                Res.string.agent_context_view_former_member
            } else {
                Res.string.member_mcp_accounts_a_member
            },
        )

@Composable
internal fun mcpAgentAccountWhoText(
    account: McpCurrentAccountSummary,
    viewerUserId: String?,
): String =
    when {
        account.kind == McpAccountKind.Shared ->
            stringResource(Res.string.thread_action_card_mcp_accounts_shared_account)
        viewerUserId != null && account.ownerUserId == viewerUserId ->
            stringResource(Res.string.thread_action_card_mcp_accounts_your_account)
        else ->
            stringResource(
                Res.string.thread_action_card_mcp_accounts_current_personal,
                mcpAgentAccountOwnerNameText(account),
            )
    }

@Composable
internal fun mcpAgentAccountLineText(
    account: McpCurrentAccountSummary?,
    viewerUserId: String?,
): String {
    if (account == null) return stringResource(Res.string.member_mcp_accounts_no_account)
    val who = mcpAgentAccountWhoText(account, viewerUserId)
    val label = account.label?.trim()?.takeIf { it.isNotEmpty() } ?: account.name?.trim()?.takeIf { it.isNotEmpty() }
    return if (label != null) stringResource(Res.string.member_mcp_accounts_line, who, label) else who
}

@Composable
private fun mcpAgentChoiceText(
    choice: McpAgentAccountChoice,
    view: McpConnectionAuthorizationView,
    appName: String,
    agentName: String,
    viewerUserId: String?,
    ownerName: String,
    usesIt: String,
    unnamed: String,
    isOff: Boolean,
): Pair<String, String> {
    val account = view.account
    val parts = mutableListOf<String>()
    fun add(part: String?) {
        if (!part.isNullOrBlank()) parts += part
    }
    return when (choice) {
        is McpAgentAccountChoice.Default,
        is McpAgentAccountChoice.Pin,
        -> {
            val opt = if (choice is McpAgentAccountChoice.Default) choice.option else (choice as McpAgentAccountChoice.Pin).option
            add(opt.label?.trim()?.takeIf { it.isNotEmpty() } ?: opt.name?.trim()?.takeIf { it.isNotEmpty() } ?: unnamed)
            if (opt.signedInByPresent) {
                val signerName =
                    opt.signedInByDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: stringResource(
                            if (opt.signedInByDeparted) {
                                Res.string.agent_context_view_former_member
                            } else {
                                Res.string.member_mcp_accounts_a_member
                            },
                        )
                add(stringResource(Res.string.member_mcp_accounts_signed_in_by, signerName))
            }
            if (choice is McpAgentAccountChoice.Default) {
                add(stringResource(Res.string.member_mcp_accounts_default_for_all))
            }
            if (opt.status != McpConnectionStatus.Ready) {
                add(mcpDrawerConnectionStatusLabel(opt.status))
            }
            if (!isOff && account?.kind == McpAccountKind.Shared && account.connectionId == opt.connectionId) {
                add(usesIt)
            }
            stringResource(Res.string.thread_action_card_mcp_accounts_shared_account) to parts.joinToString(" · ")
        }
        McpAgentAccountChoice.Shared -> {
            val defaultCandidate = view.candidates.firstOrNull { it.isServerDefault }
            if (view.binding.present) {
                add(stringResource(Res.string.member_mcp_accounts_chosen_by_admin))
            } else if (defaultCandidate != null) {
                add(defaultCandidate.name?.trim()?.takeIf { it.isNotEmpty() } ?: unnamed)
                add(stringResource(Res.string.member_mcp_accounts_default_for_all))
                if (defaultCandidate.status != McpConnectionStatus.Ready) {
                    add(mcpDrawerConnectionStatusLabel(defaultCandidate.status))
                }
            }
            if (!isOff && account?.kind == McpAccountKind.Shared) {
                add(usesIt)
            }
            stringResource(Res.string.thread_action_card_mcp_accounts_shared_account) to parts.joinToString(" · ")
        }
        McpAgentAccountChoice.Current -> {
            add(account?.label?.trim()?.takeIf { it.isNotEmpty() } ?: account?.name?.trim()?.takeIf { it.isNotEmpty() })
            add(stringResource(Res.string.member_mcp_accounts_gave_it, ownerName, agentName))
            val who = account?.let { mcpAgentAccountWhoText(it, viewerUserId) }.orEmpty()
            who to parts.joinToString(" · ")
        }
        is McpAgentAccountChoice.Personal -> {
            val opt = choice.option
            add(opt.label?.trim()?.takeIf { it.isNotEmpty() } ?: opt.name?.trim()?.takeIf { it.isNotEmpty() } ?: unnamed)
            if (opt.status != McpConnectionStatus.Ready) {
                add(mcpDrawerConnectionStatusLabel(opt.status))
            }
            if (!isOff && account?.kind == McpAccountKind.Personal && account.connectionId == opt.connectionId) {
                add(usesIt)
            }
            stringResource(Res.string.thread_action_card_mcp_accounts_your_account) to parts.joinToString(" · ")
        }
        is McpAgentAccountChoice.New -> {
            val anotherPersonal = (view.options?.personal?.connections?.size ?: 0) > 0
            val title =
                if (choice.kind == McpAccountKind.Personal) {
                    stringResource(
                        if (anotherPersonal) {
                            Res.string.thread_action_card_mcp_accounts_new_personal_another
                        } else {
                            Res.string.thread_action_card_mcp_accounts_new_personal
                        },
                        appName,
                    )
                } else {
                    stringResource(Res.string.thread_action_card_mcp_accounts_new_shared)
                }
            val detail = stringResource(Res.string.thread_action_card_mcp_accounts_opens_sign_in, appName)
            title to detail
        }
    }
}

@Composable
private fun mcpAgentBlockText(
    block: McpAgentAccountBlock,
    ownerNamed: Boolean,
    ownerName: String,
    agentName: String,
): String =
    when (block) {
        McpAgentAccountBlock.NotReady,
        McpAgentAccountBlock.CannotEnable,
        -> ""
        McpAgentAccountBlock.OwnerFirst ->
            if (ownerNamed) {
                stringResource(Res.string.member_mcp_accounts_owner_first, ownerName, agentName)
            } else {
                stringResource(Res.string.member_mcp_accounts_owner_first_unnamed, agentName)
            }
        McpAgentAccountBlock.NoShared -> stringResource(Res.string.member_mcp_accounts_no_shared)
        McpAgentAccountBlock.SharedBroken -> stringResource(Res.string.member_mcp_accounts_shared_broken, agentName)
        McpAgentAccountBlock.NoChange -> stringResource(Res.string.member_mcp_accounts_admins_pin, agentName)
    }

@Composable
internal fun mcpDrawerConnectionStatusLabel(status: McpConnectionStatus): String =
    when (status) {
        McpConnectionStatus.Ready -> stringResource(Res.string.thread_action_card_mcp_status_ready)
        McpConnectionStatus.Pending -> stringResource(Res.string.thread_action_card_mcp_status_pending)
        McpConnectionStatus.NeedsAuth -> stringResource(Res.string.thread_action_card_mcp_status_needs_auth)
        McpConnectionStatus.Expired -> stringResource(Res.string.thread_action_card_mcp_status_expired)
        McpConnectionStatus.Error -> stringResource(Res.string.thread_action_card_mcp_status_error)
    }

@Composable
internal fun mcpDrawerErrorText(error: McpDrawerActionError): String =
    when (error) {
        McpDrawerActionError.SignInFailed -> stringResource(Res.string.thread_action_card_mcp_oauth_sign_in_failed)
        McpDrawerActionError.SignInExpired -> stringResource(Res.string.thread_action_card_mcp_oauth_sign_in_expired)
        is McpDrawerActionError.FromPermission ->
            error.serverMessage?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.thread_action_card_mcp_error_forbidden)
        is McpDrawerActionError.FromError -> {
            val err = error.error
            when (err.mcpAppErrorCode()) {
                McpAppErrorCode.RateLimited -> stringResource(Res.string.thread_action_card_mcp_error_rate_limited)
                McpAppErrorCode.Unreachable -> stringResource(Res.string.thread_action_card_mcp_error_unreachable)
                McpAppErrorCode.CredentialsRejected -> stringResource(Res.string.thread_action_card_mcp_error_credentials_rejected)
                McpAppErrorCode.OAuthBusy -> stringResource(Res.string.thread_action_card_mcp_error_oauth_busy)
                McpAppErrorCode.OAuthRegistrationRejected -> {
                    val providerCode = err.mcpOAuthProviderError()
                    if (providerCode != null) {
                        stringResource(Res.string.thread_action_card_mcp_error_oauth_registration_rejected, providerCode)
                    } else {
                        stringResource(Res.string.thread_action_card_mcp_error_oauth_registration_rejected_no_code)
                    }
                }
                McpAppErrorCode.OAuthRegistrationUnsupported -> stringResource(Res.string.thread_action_card_mcp_error_oauth_registration_unsupported)
                McpAppErrorCode.OAuthDiscoveryFailed -> stringResource(Res.string.thread_action_card_mcp_error_oauth_discovery_failed)
                McpAppErrorCode.OAuthSetupFailed -> stringResource(Res.string.thread_action_card_mcp_error_oauth_setup_failed)
                McpAppErrorCode.ConnectionRequestInvalid -> stringResource(Res.string.thread_action_card_mcp_error_connection_request_invalid)
                McpAppErrorCode.HeaderNamesUnset -> stringResource(Res.string.thread_action_card_mcp_error_header_names_unset)
                McpAppErrorCode.OAuthUnsafeUrl -> stringResource(Res.string.thread_action_card_mcp_error_oauth_unsafe_url)
                McpAppErrorCode.Forbidden -> stringResource(Res.string.thread_action_card_mcp_error_forbidden)
                McpAppErrorCode.Generic ->
                    err.serverMessage?.takeIf { it.isNotBlank() }
                        ?: stringResource(Res.string.thread_action_card_mcp_error_generic)
            }
        }
    }
