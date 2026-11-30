package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId

/**
 * Pure account-choice model for the Agent's Apps drawer while `mcp_personal_accounts` is ON
 * (1:1 port of web `mcpAgentAccountChoices.ts`, botiverse/slock `#16234`, `#16240`, `#16243`,
 * `#wg-mobile-sync:#239`).
 */
@RaftCoreInternalApi sealed interface McpAgentAccountChoice {
    val key: String

    /** Server manager: App's default ("All agents") account; the Agent follows it (`connectionId: null`). */
    data class Default(val option: McpSharedAccountOption) : McpAgentAccountChoice {
        override val key: String = KEY_DEFAULT
    }

    /** Server manager: another shared account; the Agent is pinned to it. */
    data class Pin(val option: McpSharedAccountOption) : McpAgentAccountChoice {
        override val key: String = "$PIN_PREFIX${option.connectionId}"
    }

    /** Non-admin viewer: the shared account the admins set (never named, never written). */
    data object Shared : McpAgentAccountChoice {
        override val key: String = KEY_SHARED
    }

    /** The viewer's own personal account (given to this Agent). */
    data class Personal(val option: McpAccountOption) : McpAgentAccountChoice {
        override val key: String = "$PERSONAL_PREFIX${option.connectionId}"
    }

    /** Someone else's personal account the Agent uses now: shown, never offered. */
    data object Current : McpAgentAccountChoice {
        override val key: String = KEY_CURRENT
    }

    /** Start a new OAuth sign-in of [kind], given to this Agent by the callback. */
    data class New(val kind: McpAccountKind) : McpAgentAccountChoice {
        override val key: String = if (kind == McpAccountKind.Personal) KEY_NEW_PERSONAL else KEY_NEW_SHARED
    }

    companion object {
        const val KEY_DEFAULT: String = "default"
        const val KEY_SHARED: String = "shared"
        const val KEY_CURRENT: String = "current"
        const val PIN_PREFIX: String = "pin:"
        const val PERSONAL_PREFIX: String = "personal:"
        const val KEY_NEW_PERSONAL: String = "new:personal"
        const val KEY_NEW_SHARED: String = "new:shared"
    }
}

@RaftCoreInternalApi sealed interface McpAgentAccountStep {
    data class Assignment(
        val includeConnectionId: Boolean = false,
        val connectionId: String? = null,
        val enabled: Boolean? = null,
    ) : McpAgentAccountStep

    data class Give(val connectionId: String) : McpAgentAccountStep

    /** Atomic `DELETE /api/mcp/connections/:connectionId/agents/:agentId` (404 treated as already gone). */
    data class TakeBack(val connectionId: String) : McpAgentAccountStep
}

@RaftCoreInternalApi enum class McpAgentAccountBlock {
    NotReady,
    OwnerFirst,
    NoShared,
    CannotEnable,
    SharedBroken,
    NoChange,
}

@RaftCoreInternalApi data class McpAgentAccountModel(
    val choices: List<McpAgentAccountChoice>,
    val initial: String?,
    val canEnable: Boolean,
    val canPin: Boolean,
    val ownCurrent: McpAccountOption?,
    val otherPersonalCurrent: Boolean,
)

@RaftCoreInternalApi fun mcpAgentAccountModel(
    view: McpConnectionAuthorizationView,
    agentId: String,
    viewerUserId: String?,
    isOff: Boolean,
): McpAgentAccountModel {
    val options = view.options ?: McpConnectionAuthorizationOptions(personal = McpPersonalAccountOptions())
    val account = view.account
    val oauth = (view.app?.authKind ?: McpConnectionAuthKind.OAuth) == McpConnectionAuthKind.OAuth
    val sharedOptions = options.shared
    val canPin = view.viewerRole == McpConnectionViewerRole.ServerManager && sharedOptions != null
    val canEnable = view.viewerRole != McpConnectionViewerRole.Observer
    val ownCurrent = options.personal.connections.firstOrNull { agentId in it.agentIds }
    val otherPersonalCurrent =
        account?.kind == McpAccountKind.Personal &&
            ownCurrent == null &&
            !(viewerUserId != null && account.ownerUserId == viewerUserId)

    val choices = buildList {
        if (canPin) {
            for (option in sharedOptions.connections) {
                add(if (option.allAgents) McpAgentAccountChoice.Default(option) else McpAgentAccountChoice.Pin(option))
            }
        } else {
            add(McpAgentAccountChoice.Shared)
        }
        if (otherPersonalCurrent) add(McpAgentAccountChoice.Current)
        for (option in options.personal.connections) {
            add(McpAgentAccountChoice.Personal(option))
        }
        if (oauth && options.personal.canConnectPersonal) {
            add(McpAgentAccountChoice.New(McpAccountKind.Personal))
        }
        if (oauth && canPin && sharedOptions.canConnectShared) {
            add(McpAgentAccountChoice.New(McpAccountKind.Shared))
        }
    }

    val initial =
        initialAgentAccountChoice(
            view = view,
            choices = choices,
            isOff = isOff,
            canPin = canPin,
            ownCurrent = ownCurrent,
            otherPersonalCurrent = otherPersonalCurrent,
        )
    return McpAgentAccountModel(
        choices = choices,
        initial = initial,
        canEnable = canEnable,
        canPin = canPin,
        ownCurrent = ownCurrent,
        otherPersonalCurrent = otherPersonalCurrent,
    )
}

private fun initialAgentAccountChoice(
    view: McpConnectionAuthorizationView,
    choices: List<McpAgentAccountChoice>,
    isOff: Boolean,
    canPin: Boolean,
    ownCurrent: McpAccountOption?,
    otherPersonalCurrent: Boolean,
): String? {
    if (isOff) return null
    if (ownCurrent != null) return "${McpAgentAccountChoice.PERSONAL_PREFIX}${ownCurrent.connectionId}"
    if (otherPersonalCurrent) return McpAgentAccountChoice.KEY_CURRENT
    if (view.account?.kind != McpAccountKind.Shared) return null
    if (!canPin) return McpAgentAccountChoice.KEY_SHARED
    val has = { key: String -> choices.any { it.key == key } }
    if (!view.binding.present) return if (has(McpAgentAccountChoice.KEY_DEFAULT)) McpAgentAccountChoice.KEY_DEFAULT else null
    val pinned = view.binding.connectionId ?: return null
    val pinKey = "${McpAgentAccountChoice.PIN_PREFIX}$pinned"
    return if (has(pinKey)) pinKey else null
}

@RaftCoreInternalApi fun mcpAgentAccountBlock(
    choice: McpAgentAccountChoice,
    model: McpAgentAccountModel,
    view: McpConnectionAuthorizationView,
    isOff: Boolean,
): McpAgentAccountBlock? {
    if (choice is McpAgentAccountChoice.Current) return null
    if (isOff && !model.canEnable) return McpAgentAccountBlock.CannotEnable
    val sharedChoice =
        choice is McpAgentAccountChoice.Default ||
            choice is McpAgentAccountChoice.Pin ||
            choice is McpAgentAccountChoice.Shared ||
            (choice is McpAgentAccountChoice.New && choice.kind == McpAccountKind.Shared)
    if (sharedChoice && model.otherPersonalCurrent) return McpAgentAccountBlock.OwnerFirst
    val optionStatus =
        when (choice) {
            is McpAgentAccountChoice.Default -> choice.option.status
            is McpAgentAccountChoice.Pin -> choice.option.status
            is McpAgentAccountChoice.Personal -> choice.option.status
            else -> null
        }
    if (optionStatus != null && optionStatus != McpConnectionStatus.Ready && choice.key != model.initial) {
        return McpAgentAccountBlock.NotReady
    }
    if (choice is McpAgentAccountChoice.Shared && view.viewerRole != McpConnectionViewerRole.Observer && model.ownCurrent == null) {
        val defaultCandidate = view.candidates.firstOrNull { it.isServerDefault }
        if (view.binding.present) {
            if (view.account == null && !isOff) return McpAgentAccountBlock.SharedBroken
        } else if (defaultCandidate == null) {
            return McpAgentAccountBlock.NoShared
        } else if (defaultCandidate.status != McpConnectionStatus.Ready) {
            return McpAgentAccountBlock.NotReady
        }
    }
    if (choice !is McpAgentAccountChoice.New && choice.key != model.initial && mcpAgentAccountSteps(choice, model, isOff).isEmpty()) {
        return McpAgentAccountBlock.NoChange
    }
    return null
}

/**
 * What saving an existing choice writes, in order. Shared assignment always runs BEFORE `TakeBack`
 * so a refused write leaves the Agent on its existing account.
 */
@RaftCoreInternalApi fun mcpAgentAccountSteps(
    choice: McpAgentAccountChoice,
    model: McpAgentAccountModel,
    isOff: Boolean,
): List<McpAgentAccountStep> {
    val enableFlag: Boolean? = if (model.canEnable || isOff) true else null
    val takeBack: List<McpAgentAccountStep> =
        model.ownCurrent?.let { listOf(McpAgentAccountStep.TakeBack(it.connectionId)) }.orEmpty()
    return when (choice) {
        is McpAgentAccountChoice.Default ->
            listOf(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = enableFlag)) + takeBack
        is McpAgentAccountChoice.Pin ->
            listOf(
                McpAgentAccountStep.Assignment(
                    includeConnectionId = true,
                    connectionId = choice.option.connectionId,
                    enabled = enableFlag,
                )
            ) + takeBack
        is McpAgentAccountChoice.Shared ->
            buildList {
                if (enableFlag == true) add(McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true))
                addAll(takeBack)
            }
        is McpAgentAccountChoice.Personal ->
            buildList {
                add(McpAgentAccountStep.Give(choice.option.connectionId))
                if (isOff) add(McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true))
            }
        is McpAgentAccountChoice.Current,
        is McpAgentAccountChoice.New,
        -> emptyList()
    }
}

/** Follow-up writes after a new OAuth sign-in gave this Agent its new account via callback intent. */
@RaftCoreInternalApi fun mcpAgentAccountAfterSignIn(
    kind: McpAccountKind,
    model: McpAgentAccountModel,
    isOff: Boolean,
): List<McpAgentAccountStep> =
    buildList {
        if (isOff || (kind == McpAccountKind.Shared && model.canEnable)) {
            add(McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true))
        }
        if (kind == McpAccountKind.Shared) {
            model.ownCurrent?.let { add(McpAgentAccountStep.TakeBack(it.connectionId)) }
        }
    }

/** Legacy (flag OFF) initial radio key for `McpAgentConnectionDrawer`: `"default"` or `"pin:<id>"`. */
@RaftCoreInternalApi fun mcpAgentLegacyConnectionInitialChoice(
    view: McpConnectionAuthorizationView,
    authKind: McpConnectionAuthKind,
    isOff: Boolean,
): String? {
    if (isOff) return null
    val hasServerDefault = authKind == McpConnectionAuthKind.None || view.candidates.any { it.isServerDefault }
    return if (view.binding.present) {
        if (view.binding.visibleToViewer && !view.binding.connectionId.isNullOrBlank()) {
            "${McpAgentAccountChoice.PIN_PREFIX}${view.binding.connectionId}"
        } else {
            null
        }
    } else if (hasServerDefault) {
        McpAgentAccountChoice.KEY_DEFAULT
    } else {
        null
    }
}

@RaftCoreInternalApi suspend fun runMcpAgentAccountSteps(
    apiClient: RaftManagedMcpConnectApiClient,
    appId: String,
    agentId: String,
    steps: List<McpAgentAccountStep>,
    serverIdOverride: ServerId? = null,
): DataResult<Unit> {
    for (step in steps) {
        val result =
            when (step) {
                is McpAgentAccountStep.Assignment ->
                    apiClient.updateAgentAssignment(
                        appId = appId,
                        agentId = agentId,
                        includeConnectionId = step.includeConnectionId,
                        connectionId = step.connectionId,
                        enabled = step.enabled,
                        serverIdOverride = serverIdOverride,
                    )
                is McpAgentAccountStep.Give ->
                    apiClient.addConnectionAgent(
                        connectionId = step.connectionId,
                        agentId = agentId,
                        serverIdOverride = serverIdOverride,
                    )
                is McpAgentAccountStep.TakeBack ->
                    apiClient.removeConnectionAgent(
                        connectionId = step.connectionId,
                        agentId = agentId,
                        ignoreNotFound = true,
                        serverIdOverride = serverIdOverride,
                    )
            }
        if (result !is DataResult.Content) return result
    }
    return DataResult.Content(Unit)
}

/**
 * Mirrors Web `McpConnectionCandidates.tsx` `initialMcpGrantCandidate`:
 * prefers a `Ready` server-default candidate, otherwise the first `Ready` candidate, else `null`.
 */
@RaftCoreInternalApi fun initialMcpGrantCandidate(
    candidates: List<McpConnectionCandidate>,
): String? =
    candidates.firstOrNull { it.isServerDefault && it.status == McpConnectionStatus.Ready }?.connectionId
        ?: candidates.firstOrNull { it.status == McpConnectionStatus.Ready }?.connectionId

/**
 * Mirrors Web `McpConnectionCandidates.tsx` `mcpGrantConnectionId`:
 * picking the server default omits pinning (`null` -> follow server default);
 * picking any non-default candidate pins that `connectionId`.
 */
@RaftCoreInternalApi fun mcpGrantConnectionId(
    candidates: List<McpConnectionCandidate>,
    connectionId: String,
): String? =
    if (candidates.any { it.connectionId == connectionId && it.isServerDefault }) null else connectionId

/**
 * Mirrors Web `useMcpGrantChoice.body()` (`AgentAppAccessTab.tsx`):
 * - `authKind == None`: `{ "enabled": true }` (`includeConnectionId = false`)
 * - Otherwise: `{ "enabled": true, "connectionId": selectedIdOrNull }` (`includeConnectionId = true`).
 */
@RaftCoreInternalApi fun buildMcpGrantAssignmentStep(
    authKind: McpConnectionAuthKind?,
    candidates: List<McpConnectionCandidate>,
    selectedConnectionId: String?,
): McpAgentAccountStep.Assignment =
    if (authKind == McpConnectionAuthKind.None) {
        McpAgentAccountStep.Assignment(
            includeConnectionId = false,
            connectionId = null,
            enabled = true,
        )
    } else {
        McpAgentAccountStep.Assignment(
            includeConnectionId = true,
            connectionId = selectedConnectionId?.let { mcpGrantConnectionId(candidates, it) },
            enabled = true,
        )
    }
