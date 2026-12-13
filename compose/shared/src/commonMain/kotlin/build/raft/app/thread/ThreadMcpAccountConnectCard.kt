package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.ACTION_CARD_OPEN_IN_WEB_LABEL
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.DataResult
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpGiveOutcome
import build.raft.app.data.McpModelAccountsView
import build.raft.app.data.McpModelCreateAccountResult
import build.raft.app.data.McpModelPersonalAccount
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.isConnectMcpAction
import build.raft.app.data.isMcpAccountExists
import build.raft.app.data.isMcpAccountModelOff
import build.raft.app.data.isMcpSharedAccountConflict
import build.raft.app.data.mcpModelConnectKinds
import build.raft.app.data.resolvedMcpServerId
import build.raft.app.model.MemberProfile
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldClearAction
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test tags for `intent.mcp_account_connect` (`slock#18291`, `#wg-apps-ux:#63`). */
internal const val ThreadActionCardMcpAccountConnectGoneTag: String = "mcp-account-connect-gone"
internal const val McpModelConnectDialogTag: String = "mcp-model-connect-dialog"
internal const val McpModelGiveDialogTag: String = "mcp-model-give-dialog"
internal const val McpModelDialogErrorTag: String = "mcp-model-dialog-error"
internal const val McpModelDialogSearchTag: String = "mcp-model-dialog-search"
internal const val McpModelDialogOAuthWaitingTag: String = "mcp-model-dialog-oauth-waiting"
internal const val McpModelDialogOAuthOpenTag: String = "mcp-model-dialog-oauth-open"
internal const val McpModelDialogOAuthCancelTag: String = "mcp-model-dialog-oauth-cancel"
internal const val McpModelKindPersonalTag: String = "mcp-model-kind-personal"
internal const val McpModelKindSharedTag: String = "mcp-model-kind-shared"

internal fun mcpModelAgentRowTag(agentId: String): String = "mcp-model-agent-$agentId"

private const val MCP_MODEL_AGENT_SEARCH_THRESHOLD: Int = 6

/** Minimal summary of a server from the viewer's session list for cross-server card refusals. */
internal data class ThreadActionCardServerSummary(
    val id: String,
    val name: String,
    val role: String? = null,
)

internal enum class McpAccountConnectGoneKind {
    App,
    Agent,
}

/** Strips `open mcp_account_connect` buttons when `mcp_account_model` is off on this server or the target is gone. */
internal fun ActionCardSpecTree.withoutMcpAccountConnectButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction?.intent == ActionCardSpecIntent.McpAccountConnect
    }

/** Replaces `open mcp_account_connect` buttons with `Open in web` when the card lacks `mcpServerId` or `agentId`. */
internal fun ActionCardSpecTree.withMcpAccountConnectAsOpenInWeb(): ActionCardSpecTree =
    copy(
        elements =
            elements.mapValues { (_, node) ->
                val button = node as? ActionCardSpecButton
                val openAction = button?.action as? ActionCardSpecAction.Open
                if (openAction?.intent == ActionCardSpecIntent.McpAccountConnect) {
                    button.copy(
                        action = ActionCardSpecAction.OpenInWeb,
                        label = ACTION_CARD_OPEN_IN_WEB_LABEL,
                    )
                } else {
                    node
                }
            }
    )

private data class McpConnectDialogApp(
    val id: String,
    val name: String,
    val logoUrl: String?,
)

private sealed interface McpAccountConnectOpenedDialog {
    data class Connect(
        val app: McpConnectDialogApp,
        val view: McpModelAccountsView,
        val agentId: String,
    ) : McpAccountConnectOpenedDialog

    data class Give(
        val app: McpConnectDialogApp,
        val view: McpModelAccountsView,
        val account: McpModelPersonalAccount,
        val agentId: String,
    ) : McpAccountConnectOpenedDialog
}

internal data class McpAccountConnectAgentItem(
    val agentId: String,
    val name: String,
)

/** Builds the Agent picker items: [cardAgentId] first, then server order; App bots omitted unless in [initialIds]. */
internal fun mcpModelAgentPickerItems(
    orderedIds: List<String>,
    initialIds: Set<String>,
    agentsById: Map<String, MemberProfile>,
): List<McpAccountConnectAgentItem> =
    orderedIds.distinct().mapNotNull { id ->
        val profile = agentsById[id] ?: agentsById[id.lowercase()]
        val isAppBot = !profile?.managedByAppInstallId.isNullOrBlank()
        if (isAppBot && id !in initialIds) return@mapNotNull null
        val displayName =
            profile?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: profile?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
                ?: id
        McpAccountConnectAgentItem(agentId = id, name = displayName)
    }

/** Result of [rememberMcpAccountConnectCardState] merged into [ThreadActionCardSpecView]. */
internal data class McpAccountConnectCardState(
    val hidden: Boolean,
    val fallsBack: Boolean,
    val goneKind: McpAccountConnectGoneKind?,
    val busyElementKey: String?,
    val errorText: String?,
    val errorTraceId: String?,
    val open: (elementId: String) -> Unit,
    val goneNote: (@Composable () -> Unit)?,
    val dialog: (@Composable () -> Unit)?,
)

private data class McpAccountConnectError(
    val text: String,
    val traceId: String? = null,
)

private data class McpModelOutcomeStrings(
    val connected: String,
    val givenTemplate: String,
    val usesAnotherPersonalTemplate: String,
    val usesAnotherSharedTemplate: String,
    val appOffTemplate: String,
    val excludedByAdminTemplate: String,
    val notFoundTemplate: String,
    val unavailableTemplate: String,
    val otherTemplate: String,
)

private const val MCP_OUTCOME_PLACEHOLDER: String = "__RAFT_MCP_OUTCOME_NAME__"

internal data class McpFormattedOutcome(
    val text: String,
    val warning: Boolean,
)

/** Mirrors web `mcpGiveOutcomeLines`: turns server `McpGiveOutcome` into a single toast string + warning flag. */
internal fun formatMcpGiveOutcome(
    outcome: McpGiveOutcome?,
    nameOf: (String) -> String,
    connectedText: String,
    givenTemplate: String,
    usesAnotherPersonalTemplate: String,
    usesAnotherSharedTemplate: String,
    appOffTemplate: String,
    excludedByAdminTemplate: String,
    notFoundTemplate: String,
    unavailableTemplate: String,
    otherTemplate: String,
): McpFormattedOutcome {
    if (outcome == null) return McpFormattedOutcome(text = connectedText, warning = false)
    val lines = mutableListOf<String>()
    if (outcome.given.isNotEmpty()) {
        val names = outcome.given.joinToString(", ", transform = nameOf)
        lines += givenTemplate.replace(MCP_OUTCOME_PLACEHOLDER, names)
    }
    for (entry in outcome.notGiven) {
        val agentName = nameOf(entry.agentId)
        val template =
            when (entry.reason) {
                "uses_another_personal_account" -> usesAnotherPersonalTemplate
                "uses_another_shared_account" -> usesAnotherSharedTemplate
                "app_off_for_agent" -> appOffTemplate
                "excluded_by_admin" -> excludedByAdminTemplate
                "not_found" -> notFoundTemplate
                "unavailable" -> unavailableTemplate
                else -> otherTemplate
            }
        lines += template.replace(MCP_OUTCOME_PLACEHOLDER, agentName)
    }
    val text = if (lines.isNotEmpty()) lines.joinToString(" ") else connectedText
    return McpFormattedOutcome(text = text, warning = outcome.notGiven.isNotEmpty())
}

/**
 * State controller for the `intent.mcp_account_connect` (`slock#18291`, `#wg-apps-ux:#63`) button
 * on `integration:connect_mcp` cards.
 *
 * Rules mirrored verbatim from `packages/web/src/components/actions/mcpAccountConnectCard.tsx`:
 * - Hidden when `mcp_account_model` is OFF on this server (kept on another server's card), or once
 *   a press discovers the App or Agent is gone.
 * - Rendered as `Open in web` when the card lacks `mcpServerId` or `agentId`.
 * - No viewer-permission gate: any viewer may press it (including frozen / reconfirm / waiting /
 *   read-only cards), while finished/ended cards hide and ignore it.
 */
@Composable
internal fun rememberMcpAccountConnectCardState(
    messageId: String,
    card: ThreadActionCard,
    spec: ActionCardSpecCard,
    viewerServerId: String?,
    viewerServerRole: String?,
    mcpAccountModelEnabled: Boolean,
    cardServerLookup: (serverId: String) -> ThreadActionCardServerSummary?,
    serverAgentsProvider: () -> List<MemberProfile>,
    connectHost: ThreadMcpConnectCardHost?,
    onShowToast: (String) -> Unit,
    onShowWarningToast: (String) -> Unit,
    onOpenInExternalBrowser: () -> Unit,
): McpAccountConnectCardState {
    val scope = rememberCoroutineScope()
    val isConnectMcp = card.isConnectMcpAction()
    val appId = if (isConnectMcp) card.resolvedMcpServerId else null
    val agentId = if (isConnectMcp) card.agentId?.trim()?.takeIf { it.isNotEmpty() }?.lowercase() else null
    val sourceServerId = card.sourceServerId?.trim()?.takeIf { it.isNotEmpty() }
    val sourceReadOnly = sourceServerId != null && viewerServerId != null && sourceServerId != viewerServerId
    val normalizedRole = viewerServerRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val cardServer = remember(sourceReadOnly, sourceServerId, cardServerLookup) {
        if (sourceReadOnly && sourceServerId != null) cardServerLookup(sourceServerId) else null
    }
    val cardServerName = cardServer?.name?.trim()?.takeIf { it.isNotEmpty() } ?: card.targetServerName?.trim()?.takeIf { it.isNotEmpty() }
    val fallbackName = remember(spec) { mcpAccountRequestServedNames(spec).app }

    var gone by remember(messageId) { mutableStateOf<McpAccountConnectGoneKind?>(null) }
    var busyElementKey by remember(messageId) { mutableStateOf<String?>(null) }
    var error by remember(messageId) { mutableStateOf<McpAccountConnectError?>(null) }
    var opened by remember(messageId) { mutableStateOf<McpAccountConnectOpenedDialog?>(null) }

    // Pre-resolved strings for async press / callback paths.
    val strOtherServer = stringResource(Res.string.action_card_mcp_account_connect_other_server, MCP_OUTCOME_PLACEHOLDER)
    val strOtherServerUnnamed = stringResource(Res.string.action_card_mcp_account_connect_other_server_unnamed)
    val strSwitchServer = stringResource(Res.string.action_card_mcp_account_connect_switch_server, MCP_OUTCOME_PLACEHOLDER)
    val strGuest = stringResource(Res.string.action_card_mcp_account_connect_guest, MCP_OUTCOME_PLACEHOLDER)
    val strGuestUnnamed = stringResource(Res.string.action_card_mcp_account_connect_guest_unnamed)
    val strMembersCannotConnect = stringResource(Res.string.action_card_mcp_account_connect_members_cannot_connect, MCP_OUTCOME_PLACEHOLDER)
    val strNoPersonal = stringResource(Res.string.action_card_mcp_account_connect_no_personal, MCP_OUTCOME_PLACEHOLDER)
    val strGenericError = stringResource(Res.string.thread_action_card_mcp_error_generic)
    val strForbiddenError = stringResource(Res.string.thread_action_card_mcp_error_forbidden)
    val strSharedTaken = stringResource(Res.string.mcp_model_connect_shared_taken)
    val strOutcome =
        McpModelOutcomeStrings(
            connected = stringResource(Res.string.mcp_model_outcome_connected),
            givenTemplate = stringResource(Res.string.mcp_model_outcome_given, MCP_OUTCOME_PLACEHOLDER),
            usesAnotherPersonalTemplate = stringResource(Res.string.thread_action_card_mcp_account_request_not_given_uses_another_personal, MCP_OUTCOME_PLACEHOLDER),
            usesAnotherSharedTemplate = stringResource(Res.string.mcp_model_outcome_not_given_uses_another_shared, MCP_OUTCOME_PLACEHOLDER),
            appOffTemplate = stringResource(Res.string.thread_action_card_mcp_account_request_not_given_app_off_for_agent, MCP_OUTCOME_PLACEHOLDER),
            excludedByAdminTemplate = stringResource(Res.string.thread_action_card_mcp_account_request_not_given_excluded_by_admin, MCP_OUTCOME_PLACEHOLDER),
            notFoundTemplate = stringResource(Res.string.mcp_model_outcome_not_given_not_found, MCP_OUTCOME_PLACEHOLDER),
            unavailableTemplate = stringResource(Res.string.mcp_model_outcome_not_given_unavailable, MCP_OUTCOME_PLACEHOLDER),
            otherTemplate = stringResource(Res.string.thread_action_card_mcp_account_request_not_given_other, MCP_OUTCOME_PLACEHOLDER),
        )

    val latestOutcomeStrings by rememberUpdatedState(strOutcome)
    val latestAgentsProvider by rememberUpdatedState(serverAgentsProvider)
    val latestOnShowToast by rememberUpdatedState(onShowToast)
    val latestOnShowWarningToast by rememberUpdatedState(onShowWarningToast)
    val latestOnOpenInExternalBrowser by rememberUpdatedState(onOpenInExternalBrowser)

    fun agentsByIdSnapshot(): Map<String, MemberProfile> {
        val list = latestAgentsProvider()
        val map = LinkedHashMap<String, MemberProfile>(list.size * 2)
        for (member in list) {
            map[member.id.value] = member
            map[member.id.value.lowercase()] = member
        }
        return map
    }

    fun showOutcomeToast(outcome: McpGiveOutcome?) {
        val byId = agentsByIdSnapshot()
        val nameOf: (String) -> String = { id ->
            val m = byId[id] ?: byId[id.lowercase()]
            m?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: m?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
                ?: id
        }
        val strings = latestOutcomeStrings
        val formatted =
            formatMcpGiveOutcome(
                outcome = outcome,
                nameOf = nameOf,
                connectedText = strings.connected,
                givenTemplate = strings.givenTemplate,
                usesAnotherPersonalTemplate = strings.usesAnotherPersonalTemplate,
                usesAnotherSharedTemplate = strings.usesAnotherSharedTemplate,
                appOffTemplate = strings.appOffTemplate,
                excludedByAdminTemplate = strings.excludedByAdminTemplate,
                notFoundTemplate = strings.notFoundTemplate,
                unavailableTemplate = strings.unavailableTemplate,
                otherTemplate = strings.otherTemplate,
            )
        if (formatted.warning) latestOnShowWarningToast(formatted.text) else latestOnShowToast(formatted.text)
    }

    fun guestText(): String =
        if (fallbackName != null) strGuest.replace(MCP_OUTCOME_PLACEHOLDER, fallbackName) else strGuestUnnamed

    fun cannotConnectText(view: McpModelAccountsView, appName: String): String =
        when {
            view.authMode == "oauth" && normalizedRole == "guest" ->
                strGuest.replace(MCP_OUTCOME_PLACEHOLDER, appName)
            view.authMode == "oauth" && !view.membersCanConnect && normalizedRole == "member" ->
                strMembersCannotConnect.replace(MCP_OUTCOME_PLACEHOLDER, appName)
            else ->
                strNoPersonal.replace(MCP_OUTCOME_PLACEHOLDER, appName)
        }

    fun screenErrorFallback(err: ScreenError): String =
        err.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: strGenericError

    val open: (String) -> Unit = { elementId ->
        error = null
        if (appId != null && agentId != null && busyElementKey == null) {
            when {
                sourceReadOnly -> {
                    val msg =
                        when {
                            cardServer?.role?.trim()?.equals("guest", ignoreCase = true) == true -> guestText()
                            cardServer != null -> strSwitchServer.replace(MCP_OUTCOME_PLACEHOLDER, cardServer.name)
                            cardServerName != null -> strOtherServer.replace(MCP_OUTCOME_PLACEHOLDER, cardServerName)
                            else -> strOtherServerUnnamed
                        }
                    error = McpAccountConnectError(msg)
                }
                normalizedRole == "guest" -> {
                    error = McpAccountConnectError(guestText())
                }
                connectHost == null -> {
                    error = McpAccountConnectError(strGenericError)
                }
                else -> {
                    busyElementKey = elementId
                    scope.launch {
                        try {
                            val (accountsResult, profileResult) =
                                coroutineScope {
                                    val a = async { connectHost.getMcpModelAccounts(appId, sourceServerId) }
                                    val p = async { connectHost.getMcpAppProfile(appId, sourceServerId) }
                                    a.await() to p.await()
                                }
                            when (accountsResult) {
                                is DataResult.Error -> {
                                    if (accountsResult.error.code == "http_404" && !accountsResult.error.isMcpAccountModelOff()) {
                                        gone = McpAccountConnectGoneKind.App
                                    } else {
                                        error = McpAccountConnectError(screenErrorFallback(accountsResult.error), accountsResult.error.traceId)
                                    }
                                    return@launch
                                }
                                is DataResult.NoPermission -> {
                                    val msg = accountsResult.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: strForbiddenError
                                    error = McpAccountConnectError(msg, accountsResult.blocker.traceId)
                                    return@launch
                                }
                                is DataResult.Empty -> {
                                    error = McpAccountConnectError(strGenericError)
                                    return@launch
                                }
                                is DataResult.Content -> {
                                    val view = accountsResult.data
                                    val matchedAgent = view.agents.firstOrNull { it.agentId.equals(agentId, ignoreCase = true) }
                                    if (matchedAgent == null) {
                                        gone = McpAccountConnectGoneKind.Agent
                                        return@launch
                                    }
                                    val profile = (profileResult as? DataResult.Content)?.data
                                    val appName = profile?.name?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
                                    if (appName == null) {
                                        val errText =
                                            when (profileResult) {
                                                is DataResult.Error -> screenErrorFallback(profileResult.error)
                                                is DataResult.NoPermission ->
                                                    profileResult.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: strForbiddenError
                                                else -> strGenericError
                                            }
                                        val traceId =
                                            when (profileResult) {
                                                is DataResult.Error -> profileResult.error.traceId
                                                is DataResult.NoPermission -> profileResult.blocker.traceId
                                                else -> null
                                            }
                                        error = McpAccountConnectError(errText, traceId)
                                        return@launch
                                    }
                                    val app = McpConnectDialogApp(id = appId, name = appName, logoUrl = profile?.logoUrl)
                                    val mine = view.personal.firstOrNull { it.isMine }
                                    if (mine != null) {
                                        opened =
                                            McpAccountConnectOpenedDialog.Give(
                                                app = app,
                                                view = view,
                                                account = mine,
                                                agentId = matchedAgent.agentId,
                                            )
                                        return@launch
                                    }
                                    if (!mcpModelConnectKinds(view).personal) {
                                        error = McpAccountConnectError(cannotConnectText(view, app.name))
                                        return@launch
                                    }
                                    opened =
                                        McpAccountConnectOpenedDialog.Connect(
                                            app = app,
                                            view = view,
                                            agentId = matchedAgent.agentId,
                                        )
                                }
                            }
                        } finally {
                            busyElementKey = null
                        }
                    }
                }
            }
        }
    }

    val goneNote: (@Composable () -> Unit)? =
        gone?.let { kind ->
            {
                RaftMessageActionCardActions(
                    note =
                        stringResource(
                            if (kind == McpAccountConnectGoneKind.App) {
                                Res.string.action_card_mcp_account_connect_app_gone
                            } else {
                                Res.string.action_card_mcp_account_connect_agent_gone
                            }
                        ),
                    modifier = Modifier.testTag(ThreadActionCardMcpAccountConnectGoneTag),
                ) {}
            }
        }

    val dialog: (@Composable () -> Unit)? =
        when (val active = opened) {
            is McpAccountConnectOpenedDialog.Connect -> {
                {
                    if (connectHost != null) {
                        val initialIds = remember(active.agentId) { listOf(active.agentId) }
                        val items =
                            remember(active.view, active.agentId) {
                                val ordered = listOf(active.agentId) + active.view.agents.map { it.agentId }.filter { it != active.agentId }
                                mcpModelAgentPickerItems(ordered, initialIds.toSet(), agentsByIdSnapshot())
                            }
                        McpModelConnectDialog(
                            app = active.app,
                            view = active.view,
                            items = items,
                            initialAgentIds = initialIds,
                            sourceServerId = sourceServerId,
                            host = connectHost,
                            onConnected = { outcome ->
                                opened = null
                                showOutcomeToast(outcome)
                            },
                            onSharedTaken = {
                                opened = null
                                latestOnShowWarningToast(strSharedTaken)
                            },
                            onOpenInExternalBrowser = {
                                opened = null
                                latestOnOpenInExternalBrowser()
                            },
                            onClose = { opened = null },
                        )
                    }
                }
            }
            is McpAccountConnectOpenedDialog.Give -> {
                {
                    if (connectHost != null) {
                        val initialIds =
                            remember(active.account, active.agentId) {
                                (active.account.agents.map { it.agentId } + active.agentId).distinct()
                            }
                        val items =
                            remember(active.view, active.agentId, initialIds) {
                                val ordered = listOf(active.agentId) + active.view.agents.map { it.agentId }.filter { it != active.agentId }
                                mcpModelAgentPickerItems(ordered, initialIds.toSet(), agentsByIdSnapshot())
                            }
                        McpModelAgentChoiceDialog(
                            title = stringResource(Res.string.mcp_model_give_title),
                            note = stringResource(Res.string.mcp_model_connect_acts_as_you),
                            items = items,
                            initial = initialIds,
                            onSave = { selectedIds ->
                                when (val result = connectHost.putMcpModelAccountAgents(active.account.accountId, selectedIds, sourceServerId)) {
                                    is DataResult.Content -> {
                                        opened = null
                                        showOutcomeToast(result.data)
                                        null
                                    }
                                    is DataResult.Error -> McpConnectDialogError.FromScreenError(result.error)
                                    is DataResult.NoPermission ->
                                        McpConnectDialogError.Plain(
                                            message = result.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: strForbiddenError,
                                            traceId = result.blocker.traceId,
                                        )
                                    is DataResult.Empty ->
                                        McpConnectDialogError.Plain(strGenericError)
                                }
                            },
                            onClose = { opened = null },
                        )
                    }
                }
            }
            null -> null
        }

    return McpAccountConnectCardState(
        hidden = (!mcpAccountModelEnabled && !sourceReadOnly) || gone != null,
        fallsBack = appId == null || agentId == null,
        goneKind = gone,
        busyElementKey = busyElementKey,
        errorText = error?.text,
        errorTraceId = error?.traceId,
        open = open,
        goneNote = goneNote,
        dialog = dialog,
    )
}

private sealed interface McpConnectDialogError {
    val traceId: String?

    data class AlreadyConnected(val appName: String) : McpConnectDialogError {
        override val traceId: String? get() = null
    }

    data object SignInFailed : McpConnectDialogError {
        override val traceId: String? get() = null
    }

    data object SignInExpired : McpConnectDialogError {
        override val traceId: String? get() = null
    }

    data class FromScreenError(val error: ScreenError) : McpConnectDialogError {
        override val traceId: String? get() = error.traceId
    }

    data class Plain(val message: String, override val traceId: String? = null) : McpConnectDialogError
}

@Composable
private fun mcpConnectDialogErrorMessage(error: McpConnectDialogError): String =
    when (error) {
        is McpConnectDialogError.AlreadyConnected ->
            stringResource(Res.string.mcp_model_connect_exists, error.appName)
        McpConnectDialogError.SignInFailed ->
            stringResource(Res.string.mcp_model_connect_sign_in_failed)
        McpConnectDialogError.SignInExpired ->
            stringResource(Res.string.thread_action_card_mcp_oauth_sign_in_expired)
        is McpConnectDialogError.FromScreenError ->
            error.error.serverMessage?.trim()?.takeIf { it.isNotEmpty() }
                ?: mcpScreenErrorMessage(error.error)
        is McpConnectDialogError.Plain -> error.message
    }

private data class McpConnectOAuthPending(
    val attemptId: String,
    val authorizationUrl: String,
    val kind: McpAccountKind,
)

@Composable
private fun McpModelConnectDialog(
    app: McpConnectDialogApp,
    view: McpModelAccountsView,
    items: List<McpAccountConnectAgentItem>,
    initialAgentIds: List<String>,
    sourceServerId: String?,
    host: ThreadMcpConnectCardHost,
    onConnected: (McpGiveOutcome?) -> Unit,
    onSharedTaken: () -> Unit,
    onOpenInExternalBrowser: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val kinds = remember(view) { mcpModelConnectKinds(view) }
    val offersShared = kinds.shared || kinds.addShared
    val showKindChoice = offersShared && kinds.personal
    var selectedKind by remember(app.id) { mutableStateOf(McpAccountKind.Personal) }
    var selectedIds by remember(app.id, initialAgentIds) { mutableStateOf(initialAgentIds.toSet()) }
    var searchQuery by remember(app.id) { mutableStateOf("") }
    var submitting by remember(app.id) { mutableStateOf(false) }
    var dialogError by remember(app.id) { mutableStateOf<McpConnectDialogError?>(null) }
    var oauthPending by remember(app.id) { mutableStateOf<McpConnectOAuthPending?>(null) }

    val latestOnConnected by rememberUpdatedState(onConnected)
    val latestHost by rememberUpdatedState(host)

    LaunchedEffect(oauthPending?.attemptId) {
        val pending = oauthPending ?: return@LaunchedEffect
        val pollMs = latestHost.pollIntervalMillis.coerceAtLeast(10L)
        val timeoutMs = latestHost.pollTimeoutMillis.coerceAtLeast(pollMs)
        var elapsed = 0L
        while (elapsed < timeoutMs) {
            delay(pollMs)
            elapsed += pollMs
            when (val polled = latestHost.pollOAuthAttempt(pending.attemptId, sourceServerId)) {
                is DataResult.Content -> {
                    when (polled.data.status) {
                        McpOAuthAttemptStatus.Pending -> Unit
                        McpOAuthAttemptStatus.Connected -> {
                            oauthPending = null
                            latestOnConnected(if (pending.kind == McpAccountKind.Personal) polled.data.result else null)
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Failed -> {
                            oauthPending = null
                            dialogError = McpConnectDialogError.SignInFailed
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Expired -> {
                            oauthPending = null
                            dialogError = McpConnectDialogError.SignInExpired
                            return@LaunchedEffect
                        }
                    }
                }
                is DataResult.Error -> {
                    oauthPending = null
                    dialogError = McpConnectDialogError.FromScreenError(polled.error)
                    return@LaunchedEffect
                }
                is DataResult.NoPermission -> {
                    oauthPending = null
                    val msg = polled.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() }
                    dialogError =
                        if (msg != null) {
                            McpConnectDialogError.Plain(msg, polled.blocker.traceId)
                        } else {
                            McpConnectDialogError.SignInFailed
                        }
                    return@LaunchedEffect
                }
                is DataResult.Empty -> Unit
            }
        }
        oauthPending = null
        dialogError = McpConnectDialogError.SignInExpired
    }

    val canSubmit =
        !submitting &&
            oauthPending == null &&
            (selectedKind == McpAccountKind.Shared || selectedIds.isNotEmpty())
    val forbiddenFallback = stringResource(Res.string.thread_action_card_mcp_error_forbidden)
    val genericFallback = stringResource(Res.string.thread_action_card_mcp_error_generic)

    RaftDialogSheet(
        onDismissRequest = { if (!submitting) onClose() },
        closeEnabled = !submitting,
        title = stringResource(Res.string.mcp_model_connect_title, app.name),
        commitLabel =
            when {
                oauthPending != null -> null
                !host.supportsNativeOAuthStart -> stringResource(Res.string.thread_action_card_open_on_web)
                else -> stringResource(Res.string.thread_action_card_mcp_accounts_sign_in, app.name)
            },
        commitEnabled = canSubmit,
        commitLoading = submitting,
        onCommit = {
            if (!canSubmit) return@RaftDialogSheet
            dialogError = null
            if (!host.supportsNativeOAuthStart) {
                onOpenInExternalBrowser()
                return@RaftDialogSheet
            }
            submitting = true
            val chosenKind = selectedKind
            val chosenAgentIds =
                if (chosenKind == McpAccountKind.Personal) {
                    items.mapNotNull { item -> item.agentId.takeIf { it in selectedIds } }
                } else {
                    null
                }
            val isAddShared = chosenKind == McpAccountKind.Shared && kinds.addShared
            scope.launch {
                try {
                    when (
                        val result =
                            host.createMcpModelAccount(
                                appId = app.id,
                                kind = chosenKind,
                                agentIds = chosenAgentIds,
                                add = isAddShared,
                                sourceServerId = sourceServerId,
                            )
                    ) {
                        is DataResult.Content -> {
                            when (val created = result.data) {
                                is McpModelCreateAccountResult.Created -> onConnected(null)
                                is McpModelCreateAccountResult.SignInStart -> {
                                    oauthPending =
                                        McpConnectOAuthPending(
                                            attemptId = created.attemptId,
                                            authorizationUrl = created.authorizationUrl,
                                            kind = chosenKind,
                                        )
                                    host.openAuthorizationUrl(created.authorizationUrl)
                                }
                            }
                        }
                        is DataResult.Error -> {
                            when {
                                chosenKind == McpAccountKind.Shared && result.error.isMcpSharedAccountConflict() ->
                                    onSharedTaken()
                                chosenKind == McpAccountKind.Personal && result.error.isMcpAccountExists() ->
                                    dialogError = McpConnectDialogError.AlreadyConnected(app.name)
                                else ->
                                    dialogError = McpConnectDialogError.FromScreenError(result.error)
                            }
                        }
                        is DataResult.NoPermission -> {
                            val msg = result.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: forbiddenFallback
                            dialogError = McpConnectDialogError.Plain(msg, result.blocker.traceId)
                        }
                        is DataResult.Empty -> {
                            dialogError = McpConnectDialogError.Plain(genericFallback)
                        }
                    }
                } finally {
                    submitting = false
                }
            }
        },
        modifier = Modifier.testTag(McpModelConnectDialogTag),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showKindChoice) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RaftText(
                        text = stringResource(Res.string.mcp_model_connect_whose),
                        style = RaftTheme.typography.label,
                        color = RaftTheme.colors.foreground,
                    )
                    RaftRadioGroup {
                        RaftRadioRow(
                            label =
                                stringResource(
                                    if (kinds.addShared) {
                                        Res.string.mcp_model_connect_add_shared
                                    } else {
                                        Res.string.mcp_model_shared_title
                                    }
                                ),
                            selected = selectedKind == McpAccountKind.Shared,
                            onClick = {
                                selectedKind = McpAccountKind.Shared
                                dialogError = null
                            },
                            enabled = !submitting && oauthPending == null,
                            modifier = Modifier.testTag(McpModelKindSharedTag),
                        )
                        RaftRadioRow(
                            label = stringResource(Res.string.mcp_model_personal_mine),
                            selected = selectedKind == McpAccountKind.Personal,
                            onClick = {
                                selectedKind = McpAccountKind.Personal
                                dialogError = null
                            },
                            enabled = !submitting && oauthPending == null,
                            modifier = Modifier.testTag(McpModelKindPersonalTag),
                        )
                    }
                }
            }

            if (selectedKind == McpAccountKind.Shared) {
                RaftText(
                    text =
                        stringResource(
                            if (kinds.addShared) {
                                Res.string.mcp_model_connect_add_shared_agents
                            } else {
                                Res.string.mcp_model_connect_all_agents_later
                            }
                        ),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RaftText(
                        text = stringResource(Res.string.mcp_model_connect_which),
                        style = RaftTheme.typography.label,
                        color = RaftTheme.colors.foreground,
                    )
                    McpModelAgentChecklist(
                        items = items,
                        selectedIds = selectedIds,
                        searchQuery = searchQuery,
                        onSearchChange = { searchQuery = it },
                        enabled = !submitting && oauthPending == null,
                        onToggle = { id, checked ->
                            selectedIds = if (checked) selectedIds + id else selectedIds - id
                        },
                    )
                    RaftText(
                        text = stringResource(Res.string.mcp_model_connect_acts_as_you),
                        style = RaftTheme.typography.footnote,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
            }

            val pending = oauthPending
            if (pending != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(McpModelDialogOAuthWaitingTag),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RaftBanner(
                        description = stringResource(Res.string.thread_action_card_mcp_oauth_waiting),
                        status = RaftBannerStatus.Info,
                        size = RaftBannerSize.Sm,
                        pending = true,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_mcp_oauth_open_sign_in_page),
                            onClick = { host.openAuthorizationUrl(pending.authorizationUrl) },
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(McpModelDialogOAuthOpenTag),
                        )
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_mcp_oauth_cancel_sign_in),
                            onClick = { oauthPending = null },
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(McpModelDialogOAuthCancelTag),
                        )
                    }
                }
            }

            val err = dialogError
            if (err != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(McpModelDialogErrorTag),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RaftBanner(
                        description = mcpConnectDialogErrorMessage(err),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    err.traceId?.takeIf { it.isNotBlank() }?.let { RaftTraceIdNote(it) }
                }
            }
        }
    }
}

@Composable
private fun McpModelAgentChoiceDialog(
    title: String,
    note: String,
    items: List<McpAccountConnectAgentItem>,
    initial: List<String>,
    onSave: suspend (List<String>) -> McpConnectDialogError?,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedIds by remember(initial) { mutableStateOf(initial.toSet()) }
    var searchQuery by remember(title) { mutableStateOf("") }
    var saving by remember(title) { mutableStateOf(false) }
    var saveError by remember(title) { mutableStateOf<McpConnectDialogError?>(null) }

    RaftDialogSheet(
        onDismissRequest = { if (!saving) onClose() },
        closeEnabled = !saving,
        title = title,
        commitLabel = stringResource(Res.string.common_save),
        commitEnabled = !saving,
        commitLoading = saving,
        onCommit = {
            if (saving) return@RaftDialogSheet
            saveError = null
            saving = true
            val orderedSelected = items.mapNotNull { item -> item.agentId.takeIf { it in selectedIds } }
            scope.launch {
                try {
                    saveError = onSave(orderedSelected)
                } finally {
                    saving = false
                }
            }
        },
        modifier = Modifier.testTag(McpModelGiveDialogTag),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            McpModelAgentChecklist(
                items = items,
                selectedIds = selectedIds,
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
                enabled = !saving,
                onToggle = { id, checked ->
                    selectedIds = if (checked) selectedIds + id else selectedIds - id
                },
            )
            RaftText(
                text = note,
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
            )
            val err = saveError
            if (err != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(McpModelDialogErrorTag),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RaftBanner(
                        description = mcpConnectDialogErrorMessage(err),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    err.traceId?.takeIf { it.isNotBlank() }?.let { RaftTraceIdNote(it) }
                }
            }
        }
    }
}

@Composable
private fun McpModelAgentChecklist(
    items: List<McpAccountConnectAgentItem>,
    selectedIds: Set<String>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    enabled: Boolean,
    onToggle: (agentId: String, checked: Boolean) -> Unit,
) {
    if (items.size >= MCP_MODEL_AGENT_SEARCH_THRESHOLD) {
        RaftTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = stringResource(Res.string.mcp_model_agents_search),
            enabled = enabled,
            trailingAction =
                if (searchQuery.isNotEmpty()) {
                    { RaftTextFieldClearAction(onClear = { onSearchChange("") }) }
                } else {
                    null
                },
            modifier = Modifier.fillMaxWidth().testTag(McpModelDialogSearchTag),
        )
    }
    val trimmedQuery = searchQuery.trim()
    val filtered =
        remember(items, trimmedQuery) {
            if (trimmedQuery.isEmpty()) {
                items
            } else {
                items.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
            }
        }
    when {
        items.isEmpty() -> {
            RaftText(
                text = stringResource(Res.string.mcp_model_agents_none),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        filtered.isEmpty() -> {
            RaftText(
                text = stringResource(Res.string.mcp_model_agents_no_match),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        else -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (item in filtered) {
                    RaftCheckboxRow(
                        label = item.name,
                        checked = item.agentId in selectedIds,
                        onCheckedChange = { checked -> onToggle(item.agentId, checked) },
                        enabled = enabled,
                        modifier = Modifier.testTag(mcpModelAgentRowTag(item.agentId)),
                    )
                }
            }
        }
    }
}
