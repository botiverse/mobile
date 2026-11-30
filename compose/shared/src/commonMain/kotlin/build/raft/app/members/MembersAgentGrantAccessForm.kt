@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentGrantableApp
import build.raft.app.data.DataResult
import build.raft.app.data.McpAgentAppView
import build.raft.app.data.McpConnectionAuthKind
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpConnectionStatus
import build.raft.app.data.buildMcpGrantAssignmentStep
import build.raft.app.data.initialMcpGrantCandidate
import build.raft.app.model.MemberId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

// Inline "Grant access" form on the Agent profile's Apps tab (mirrors web `AgentAppAccessTab.tsx`
// `GrantAccessForm`, `GrantableAppOption`, `GrantScopeCheckbox`, `McpConnectionCandidates`,
// `useMcpGrantChoice` — botiverse/slock #17616 / #17617, task #proj-mobile:#477).

internal const val MembersAgentGrantAccessButtonTag = "agent-grant-access-button"
internal const val MembersAgentGrantAccessFormTag = "agent-grant-access-form"
internal const val MembersAgentGrantAccessConfirmTag = "agent-grant-access-confirm"
internal const val MembersAgentGrantAccessCancelTag = "agent-grant-access-cancel"
internal const val MembersAgentGrantMcpConnectionTag = "agent-grant-mcp-connection"
internal const val MembersAgentGrantMcpNoConnectionTag = "agent-grant-mcp-no-connection"

internal fun membersAgentGrantOptionTag(id: String): String = "agent-grant-option-$id"

internal fun membersAgentGrantScopeTag(scope: String): String = "agent-grant-scope-$scope"

internal fun membersAgentGrantMcpCandidateTag(connectionId: String): String =
    "agent-grant-mcp-candidate-$connectionId"

internal sealed interface MembersGrantableAppOption {
    val id: String
    val name: String
    val description: String?

    data class Ordinary(val app: AgentGrantableApp) : MembersGrantableAppOption {
        override val id: String get() = app.clientId
        override val name: String get() = app.name
        override val description: String? get() = app.description
    }

    data class Mcp(val app: McpAgentAppView) : MembersGrantableAppOption {
        override val id: String get() = app.id
        override val name: String get() = app.name
        override val description: String? get() = app.description
    }
}

private sealed interface McpGrantAuthLoadState {
    data object Idle : McpGrantAuthLoadState

    data object Loading : McpGrantAuthLoadState

    data class Loaded(val view: McpConnectionAuthorizationView) : McpGrantAuthLoadState

    data class Failed(val error: McpDrawerActionError) : McpGrantAuthLoadState
}

@Composable
internal fun MembersAgentGrantAccessForm(
    agentId: MemberId,
    grantableMcpApps: List<McpAgentAppView>,
    onLoadGrantableApps: (suspend (MemberId) -> DataResult<List<AgentGrantableApp>>)?,
    onGrantAppAccess: (suspend (agentId: MemberId, clientId: String, scopes: List<String>) -> DataResult<Unit>)?,
    mcpHost: MembersAgentMcpAppsHost?,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val loadFailedFallback = stringResource(Res.string.member_app_load_grantable_failed)
    val grantFailedFallback = stringResource(Res.string.member_app_grant_failed)
    val unnamedConnection = stringResource(Res.string.thread_action_card_mcp_connection_unnamed)
    val defaultBadge = stringResource(Res.string.member_label_default)
    val followsDefaultHint = stringResource(Res.string.member_mcp_hint_follows_default)
    val pinnedHint = stringResource(Res.string.member_mcp_hint_pinned)

    val hasOrdinaryLoader = onLoadGrantableApps != null
    val currentLoadGrantableApps by rememberUpdatedState(onLoadGrantableApps)
    val currentGrantAppAccess by rememberUpdatedState(onGrantAppAccess)
    val currentAgentId by rememberUpdatedState(agentId)

    var ordinaryApps by remember(agentId, hasOrdinaryLoader) {
        mutableStateOf<List<AgentGrantableApp>?>(if (!hasOrdinaryLoader) emptyList() else null)
    }
    var loadError by remember(agentId, hasOrdinaryLoader) {
        mutableStateOf<Pair<String, String?>?>(null)
    }
    var selectedOptionId by remember(agentId) { mutableStateOf<String?>(null) }
    var selectedIsMcp by remember(agentId) { mutableStateOf(false) }
    var selectedScopes by remember(agentId) { mutableStateOf<Set<String>>(emptySet()) }
    var saving by remember(agentId) { mutableStateOf(false) }
    var submitError by remember(agentId) { mutableStateOf<Pair<String, String?>?>(null) }
    var submitMcpError by remember(agentId) { mutableStateOf<McpDrawerActionError?>(null) }

    LaunchedEffect(agentId, hasOrdinaryLoader) {
        if (!hasOrdinaryLoader) return@LaunchedEffect
        val loader = currentLoadGrantableApps ?: return@LaunchedEffect
        ordinaryApps = null
        loadError = null
        when (val result = loader(agentId)) {
            is DataResult.Content -> {
                ordinaryApps = result.data
                loadError = null
            }
            is DataResult.Empty -> {
                ordinaryApps = emptyList()
                loadError = null
            }
            is DataResult.NoPermission -> {
                ordinaryApps = null
                val msg = result.blocker.serverMessage?.takeIf { it.isNotBlank() } ?: loadFailedFallback
                loadError = msg to result.blocker.traceId
            }
            is DataResult.Error -> {
                ordinaryApps = null
                val msg = result.error.serverMessage?.takeIf { it.isNotBlank() } ?: loadFailedFallback
                loadError = msg to result.error.traceId
            }
        }
    }

    val options =
        remember(ordinaryApps, grantableMcpApps) {
            buildList {
                ordinaryApps.orEmpty().forEach { add(MembersGrantableAppOption.Ordinary(it)) }
                grantableMcpApps.forEach { add(MembersGrantableAppOption.Mcp(it)) }
            }
        }
    val selectedOption =
        remember(options, selectedOptionId, selectedIsMcp) {
            val targetId = selectedOptionId ?: return@remember null
            options.firstOrNull { option ->
                option.id == targetId && (option is MembersGrantableAppOption.Mcp) == selectedIsMcp
            }
        }
    val selectedMcpId = (selectedOption as? MembersGrantableAppOption.Mcp)?.app?.id

    var mcpAuthState by remember(agentId, selectedMcpId) {
        mutableStateOf<McpGrantAuthLoadState>(
            if (selectedMcpId != null) McpGrantAuthLoadState.Loading else McpGrantAuthLoadState.Idle,
        )
    }
    var pickedMcpConnectionId by remember(agentId, selectedMcpId) { mutableStateOf<String?>(null) }

    LaunchedEffect(agentId, selectedMcpId, mcpHost) {
        val targetMcpId = selectedMcpId ?: return@LaunchedEffect
        val activeHost = mcpHost
        if (activeHost == null) {
            mcpAuthState = McpGrantAuthLoadState.Idle
            return@LaunchedEffect
        }
        mcpAuthState = McpGrantAuthLoadState.Loading
        when (val res = activeHost.loadConnectionAuthorization(targetMcpId, agentId)) {
            is DataResult.Content -> mcpAuthState = McpGrantAuthLoadState.Loaded(res.data)
            is DataResult.NoPermission ->
                mcpAuthState =
                    McpGrantAuthLoadState.Failed(
                        McpDrawerActionError.FromPermission(res.blocker.serverMessage, res.blocker.traceId),
                    )
            is DataResult.Error ->
                mcpAuthState = McpGrantAuthLoadState.Failed(McpDrawerActionError.FromError(res.error))
            is DataResult.Empty ->
                mcpAuthState = McpGrantAuthLoadState.Failed(McpDrawerActionError.FromPermission(null, null))
        }
    }

    val loadedMcpView = (mcpAuthState as? McpGrantAuthLoadState.Loaded)?.view
    val mcpCandidates = loadedMcpView?.candidates.orEmpty()
    val effectiveMcpConnectionId =
        remember(pickedMcpConnectionId, mcpCandidates) {
            pickedMcpConnectionId ?: initialMcpGrantCandidate(mcpCandidates)
        }
    val mcpNeedsConnectionChoice = loadedMcpView?.app?.authKind != McpConnectionAuthKind.None

    val canConfirm =
        when (selectedOption) {
            is MembersGrantableAppOption.Ordinary -> onGrantAppAccess != null && selectedScopes.isNotEmpty()
            is MembersGrantableAppOption.Mcp -> mcpHost != null && loadedMcpView != null
            null -> false
        }

    val displayedSubmitErrorText: Pair<String, String?>? =
        submitError ?: submitMcpError?.let { err ->
            val traceId =
                when (err) {
                    is McpDrawerActionError.FromError -> err.error.traceId
                    is McpDrawerActionError.FromPermission -> err.traceId
                    else -> null
                }
            mcpDrawerErrorText(err) to traceId
        }

    RaftCard(
        modifier = modifier.fillMaxWidth().testTag(MembersAgentGrantAccessFormTag),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.member_app_grant_title),
                    style = RaftTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = RaftTheme.colors.foreground,
                )
                RaftText(
                    text = stringResource(Res.string.member_app_grant_description),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }

            loadError?.let { (message, traceId) ->
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    RaftTraceIdNote(traceId)
                }
            }

            displayedSubmitErrorText?.let { (message, traceId) ->
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    RaftTraceIdNote(traceId)
                }
            }

            if (ordinaryApps == null && grantableMcpApps.isEmpty() && loadError == null) {
                RaftText(
                    text = stringResource(Res.string.common_loading),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundHint,
                )
            } else if (options.isEmpty() && loadError == null) {
                RaftText(
                    text = stringResource(Res.string.member_app_no_grantable_apps),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundHint,
                )
            } else if (options.isNotEmpty()) {
                RaftListRowGroup(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { index, option ->
                        val isMcpOption = option is MembersGrantableAppOption.Mcp
                        val isSelected = selectedOption?.id == option.id && (selectedOption is MembersGrantableAppOption.Mcp) == isMcpOption
                        val optionDescription = option.description?.trim()?.takeIf { it.isNotEmpty() }
                        key("${if (isMcpOption) "mcp" else "oauth"}:${option.id}") {
                            RaftListRow(
                                title = option.name,
                                description = optionDescription,
                                wrapDescription = true,
                                selected = isSelected,
                                enabled = !saving,
                                divider = index > 0,
                                leading = {
                                    RaftContentLucideIcon(
                                        name = RaftLucideIconName.AppWindow,
                                        size = 18.dp,
                                    )
                                },
                                onClick = {
                                    selectedOptionId = option.id
                                    selectedIsMcp = isMcpOption
                                    submitError = null
                                    submitMcpError = null
                                    selectedScopes =
                                        when (option) {
                                            is MembersGrantableAppOption.Ordinary -> option.app.scopes.toSet()
                                            is MembersGrantableAppOption.Mcp -> emptySet()
                                        }
                                },
                                modifier = Modifier.testTag(membersAgentGrantOptionTag(option.id)),
                            )
                        }
                    }
                }
            }

            when (selectedOption) {
                is MembersGrantableAppOption.Ordinary -> {
                    val availableScopes = selectedOption.app.scopes
                    if (availableScopes.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RaftText(
                                text = stringResource(Res.string.member_app_grant_scopes),
                                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                                color = RaftTheme.colors.foregroundMuted,
                            )
                            availableScopes.forEach { scopeName ->
                                key(scopeName) {
                                    RaftCheckboxRow(
                                        label = membersGrantScopePlainLabel(scopeName),
                                        checked = scopeName in selectedScopes,
                                        enabled = !saving,
                                        onCheckedChange = { checked ->
                                            selectedScopes =
                                                if (checked) {
                                                    selectedScopes + scopeName
                                                } else {
                                                    selectedScopes - scopeName
                                                }
                                            submitError = null
                                        },
                                        modifier = Modifier.testTag(membersAgentGrantScopeTag(scopeName)),
                                    )
                                }
                            }
                        }
                    }
                }

                is MembersGrantableAppOption.Mcp -> {
                    when (val auth = mcpAuthState) {
                        McpGrantAuthLoadState.Idle -> Unit
                        McpGrantAuthLoadState.Loading ->
                            RaftText(
                                text = stringResource(Res.string.common_loading),
                                style = RaftTheme.typography.callout,
                                color = RaftTheme.colors.foregroundHint,
                            )
                        is McpGrantAuthLoadState.Failed -> {
                            val traceId =
                                when (val err = auth.error) {
                                    is McpDrawerActionError.FromError -> err.error.traceId
                                    is McpDrawerActionError.FromPermission -> err.traceId
                                    else -> null
                                }
                            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                RaftBanner(
                                    description = stringResource(Res.string.member_mcp_drawer_load_failed),
                                    status = RaftBannerStatus.Warning,
                                    size = RaftBannerSize.Sm,
                                )
                                RaftTraceIdNote(traceId)
                            }
                        }
                        is McpGrantAuthLoadState.Loaded -> {
                            if (mcpNeedsConnectionChoice) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().testTag(MembersAgentGrantMcpConnectionTag),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RaftText(
                                        text = stringResource(Res.string.member_app_mcp_grant_connection),
                                        style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                                        color = RaftTheme.colors.foregroundMuted,
                                    )
                                    val candidates = auth.view.candidates
                                    if (candidates.isNotEmpty()) {
                                        RaftRadioGroup(Modifier.fillMaxWidth()) {
                                            candidates.forEach { candidate ->
                                                val label =
                                                    candidate.name?.trim()?.takeIf { it.isNotEmpty() }
                                                        ?: unnamedConnection
                                                val statusText = mcpDrawerConnectionStatusLabel(candidate.status)
                                                val hint = if (candidate.isServerDefault) followsDefaultHint else pinnedHint
                                                val ready = candidate.status == McpConnectionStatus.Ready
                                                key(candidate.connectionId) {
                                                    RaftRadioRow(
                                                        label = label,
                                                        description = "$statusText · $hint",
                                                        badge = if (candidate.isServerDefault) defaultBadge else null,
                                                        badgeAppearance = RaftBadgeAppearance.Soft,
                                                        badgeVariant = RaftBadgeVariant.Success,
                                                        selected = effectiveMcpConnectionId == candidate.connectionId,
                                                        enabled = !saving && ready,
                                                        onClick = {
                                                            pickedMcpConnectionId = candidate.connectionId
                                                            submitError = null
                                                            submitMcpError = null
                                                        },
                                                        modifier =
                                                            Modifier.testTag(
                                                                membersAgentGrantMcpCandidateTag(candidate.connectionId),
                                                            ),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (candidates.none { it.status == McpConnectionStatus.Ready }) {
                                        RaftText(
                                            text = stringResource(Res.string.member_app_mcp_grant_no_connection),
                                            style = RaftTheme.typography.footnote,
                                            color = RaftTheme.colors.foregroundMuted,
                                            modifier = Modifier.testTag(MembersAgentGrantMcpNoConnectionTag),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                null -> Unit
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onCancel,
                    enabled = !saving,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag(MembersAgentGrantAccessCancelTag),
                )
                RaftButton(
                    text = stringResource(Res.string.member_app_grant_confirm),
                    onClick = {
                        val chosen = selectedOption ?: return@RaftButton
                        if (saving) return@RaftButton
                        val submitAgentId = agentId
                        submitError = null
                        submitMcpError = null
                        saving = true
                        scope.launch {
                            try {
                                when (chosen) {
                                    is MembersGrantableAppOption.Ordinary -> {
                                        val grantCallback = currentGrantAppAccess ?: return@launch
                                        val orderedScopes = chosen.app.scopes.filter { it in selectedScopes }
                                        val result = grantCallback(submitAgentId, chosen.app.clientId, orderedScopes)
                                        if (currentAgentId != submitAgentId) return@launch
                                        when (result) {
                                            is DataResult.Content -> onDone()
                                            is DataResult.NoPermission -> {
                                                val msg =
                                                    result.blocker.serverMessage?.takeIf { it.isNotBlank() }
                                                        ?: grantFailedFallback
                                                submitError = msg to result.blocker.traceId
                                            }
                                            is DataResult.Error -> {
                                                val msg =
                                                    result.error.serverMessage?.takeIf { it.isNotBlank() }
                                                        ?: grantFailedFallback
                                                submitError = msg to result.error.traceId
                                            }
                                            is DataResult.Empty -> {
                                                submitError = grantFailedFallback to null
                                            }
                                        }
                                    }
                                    is MembersGrantableAppOption.Mcp -> {
                                        val activeHost = mcpHost ?: return@launch
                                        val view = loadedMcpView ?: return@launch
                                        val step =
                                            buildMcpGrantAssignmentStep(
                                                authKind = view.app?.authKind,
                                                candidates = view.candidates,
                                                selectedConnectionId = effectiveMcpConnectionId,
                                            )
                                        val result = activeHost.runAccountSteps(chosen.app.id, submitAgentId, listOf(step))
                                        if (currentAgentId != submitAgentId) return@launch
                                        when (result) {
                                            is DataResult.Content -> onDone()
                                            is DataResult.NoPermission -> {
                                                submitMcpError =
                                                    McpDrawerActionError.FromPermission(
                                                        result.blocker.serverMessage,
                                                        result.blocker.traceId,
                                                    )
                                            }
                                            is DataResult.Error -> {
                                                submitMcpError = McpDrawerActionError.FromError(result.error)
                                            }
                                            is DataResult.Empty -> {
                                                submitError = grantFailedFallback to null
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (currentAgentId == submitAgentId) {
                                    saving = false
                                }
                            }
                        }
                    },
                    enabled = canConfirm && !saving,
                    loading = saving,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag(MembersAgentGrantAccessConfirmTag),
                )
            }
        }
    }
}

/**
 * Plain-word OAuth scope description (mirrors `PlainScope` in `GrantScopeCheckbox.tsx`,
 * `slock#17617`): never shows raw scope identifiers for known scopes.
 */
@Composable
internal fun membersGrantScopePlainLabel(scope: String): String =
    when (scope) {
        "openid" -> stringResource(Res.string.in_app_browser_scope_openid)
        "profile" -> stringResource(Res.string.in_app_browser_scope_profile)
        "email" -> stringResource(Res.string.in_app_browser_scope_email)
        "identity" -> stringResource(Res.string.in_app_browser_scope_identity)
        "agent:read" -> stringResource(Res.string.in_app_browser_scope_agent_read)
        "agent_computer:read" -> stringResource(Res.string.in_app_browser_scope_agent_computer_read)
        "app:read" -> stringResource(Res.string.in_app_browser_scope_app_read)
        "agent:event:write" -> stringResource(Res.string.in_app_browser_scope_agent_event_write)
        "agent:notification:write" -> stringResource(Res.string.in_app_browser_scope_agent_notification_write)
        "agent:voice" -> stringResource(Res.string.in_app_browser_scope_agent_voice)
        else -> scope
    }
