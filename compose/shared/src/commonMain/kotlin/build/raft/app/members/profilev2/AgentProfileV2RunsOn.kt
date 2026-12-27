package build.raft.app.members.profilev2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.BindClaudeLimitResetFlag
import build.raft.app.ComputerRuntimeUsageController
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.RaftComputersIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.computerRuntimeUsageResetText
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.EnsureServerModelLabelCatalog
import build.raft.app.data.RaftModelLabelCatalogs
import build.raft.app.data.RaftRuntimeCatalogNames
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.canViewMachineRuntimeAccountUsage
import build.raft.app.data.isPlausibleUsageResetAt
import build.raft.app.data.observeRuntimeCatalogIsDeprecated
import build.raft.app.localized
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersAgentCardOriginInputs
import build.raft.app.members.MembersAgentCardOriginRow
import build.raft.app.members.MembersAgentInfoField
import build.raft.app.members.MembersAgentRuntimeConfigResolution
import build.raft.app.members.MembersAgentRuntimeModelInputs
import build.raft.app.members.MembersMachineRunLabel
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.members.membersAgentComputerVersionText
import build.raft.app.members.membersAgentRuntimeModelDisplayLabel
import build.raft.app.members.membersComputerName
import build.raft.app.members.membersInfoValueStyle
import build.raft.app.members.membersReasoningEffortDisplayLabel
import build.raft.app.members.membersResolveDisplayedReasoningEffort
import build.raft.app.members.toMembersRuntimeConfigResolution
import build.raft.app.members.toMembersRuntimeModelValue
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.rememberRuntimeUsageNowMillis
import build.raft.app.resources.*
import build.raft.app.runtimeLabelWithStatus
import build.raft.app.runtimeUsagePercentUsed
import build.raft.designsystem.components.LocalRaftListRowIconSize
import build.raft.designsystem.components.LocalRaftListRowInks
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDescriptionList
import build.raft.designsystem.components.RaftDescriptionListDirection
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

private val AgentProfileV2PanelInsetStart = 48.dp
private val AgentProfileV2PanelInsetEnd = 16.dp

/**
 * Reads account usage for the agent's runtime on its Computer (web `useAgentAccountUsage.ts`,
 * slock #19389), sharing [LocalMembersRuntimeAccountUsageAccess]'s store. Only reads when
 * [enabled] is true, the agent is non-external, its Computer is online, and the viewer satisfies
 * [canViewMachineRuntimeAccountUsage].
 */
@Composable
internal fun rememberAgentProfileV2AccountUsage(
    agentId: String,
    runtimeId: String?,
    machineId: String?,
    computerOnline: Boolean,
    computer: ComputerSummary?,
    isExternalAgent: Boolean,
    enabled: Boolean,
): AgentProfileV2AccountUsage {
    val access = LocalMembersRuntimeAccountUsageAccess.current
    val provider = RuntimeAccountUsageProvider.forRuntime(runtimeId)
    val cleanMachineId = machineId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanServerId = access?.serverId?.trim()?.takeIf { it.isNotEmpty() }
    val owner = access?.owner
    val computersState = access?.computersStateFlow?.collectAsState()?.value
    val resolvedMachine =
        computer
            ?: cleanMachineId?.let { id ->
                cleanServerId?.let { sid ->
                    computersState?.serverSlices?.get(sid)?.machines?.firstOrNull { it.id == id }
                }
            }
    val canView =
        if (access == null || cleanServerId == null || cleanMachineId == null) {
            false
        } else {
            access.canViewMachine?.invoke(cleanServerId, cleanMachineId)
                ?: run {
                    val viewer = access.viewer ?: return@run false
                    val machine = resolvedMachine ?: return@run false
                    canViewMachineRuntimeAccountUsage(
                        attachedByCurrentUser = machine.attachedByCurrentUser,
                        creatorId = machine.creatorUserId,
                        currentUserId = viewer.currentUserId,
                        canEditMachines = viewer.canEditMachines,
                    )
                }
        }
    val canRead = enabled && !isExternalAgent && computerOnline && canView && provider != null && owner != null && cleanServerId != null && cleanMachineId != null
    val key =
        if (canRead) {
            build.raft.app.data.RuntimeAccountUsageKey(
                owner = owner!!,
                serverId = cleanServerId!!,
                machineId = cleanMachineId!!,
                provider = provider!!,
            )
        } else {
            null
        }
    val scope = rememberCoroutineScope()
    val nowMillis = rememberRuntimeUsageNowMillis()
    val controller =
        remember(key, access) {
            if (key == null || access == null) {
                null
            } else {
                ComputerRuntimeUsageController(
                    key = key,
                    store = access.store,
                    scope = scope,
                    log = { message -> access.log("profilev2_$message") },
                    onIdentityChanged = access.onIdentityChanged,
                    nowMillis = nowMillis,
                )
            }
        }
    DisposableEffect(controller) { onDispose { controller?.cancel() } }
    BindClaudeLimitResetFlag(controller, access?.serverFeatureFlags)
    LaunchedEffect(controller) { controller?.start() }

    if (!canRead || controller == null) return AgentProfileV2AccountUsage.None
    val available = ((controller.load as? RuntimeAccountUsageLoad.Loaded)?.read as? RuntimeAccountUsageRead.Available)
    return resolveAgentProfileV2AccountUsage(
        snapshot = available?.snapshot,
        agentId = agentId,
        signedOutOnComputer = false,
    )
}

/**
 * Runs on accordion card (web `AgentProfileRunsOn.tsx`, slock #19389/#19395):
 * Computer and Runtime & model expand in place, one open at a time.
 *
 * Computer expanded panel:
 * - Two-column horizontal [RaftDescriptionList] (Status, System, Version, Agents)
 * - `"Open <name>"` [RaftTextLink] opening the Computer detail page (no repeated heading)
 * - Inset [migrationContent] (kept mounted even while closed so Actions -> Move opens it directly)
 *
 * Runtime & model expanded panel:
 * - Runtime value turns `warningStrong` when any Account window is >= 80% or used up
 * - Horizontal [RaftDescriptionList] (Runtime, Model, Reasoning)
 * - Account section with one-line windows (`label · value`, warning color >= 80%)
 * - Inset small outline `"Edit"` button pushing the Runtime & model sub-page
 */
@Composable
internal fun AgentProfileV2RunsOnCard(
    member: MemberProfile,
    summary: AgentDetailSummary?,
    isExternalAgent: Boolean,
    machineStatusRow: MembersMachineStatusRow,
    computer: ComputerSummary?,
    agentsOnComputerCount: Int,
    onOpenComputer: (() -> Unit)?,
    cardOrigin: MembersAgentCardOriginInputs,
    runtimeModels: MembersAgentRuntimeModelInputs,
    agentStatusIndicatorState: RaftAgentStatusIndicatorState?,
    serverId: String?,
    timeContext: RaftTimeContext,
    accountUsage: AgentProfileV2AccountUsage,
    openRow: AgentProfileV2ExpandingRow?,
    onToggleRow: (AgentProfileV2ExpandingRow) -> Unit,
    onEditRuntime: (() -> Unit)?,
    hasMigration: Boolean,
    migrationContent: @Composable (computerExpanded: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val computerExpanded = openRow == AgentProfileV2ExpandingRow.Computer
    val runtimeExpanded = openRow == AgentProfileV2ExpandingRow.Runtime

    RaftListRowGroup(modifier = modifier.fillMaxWidth().testTag("agent-profile-runs-on-card")) {
        AgentProfileV2ComputerAccordionItem(
            member = member,
            summary = summary,
            isExternalAgent = isExternalAgent,
            machineStatusRow = machineStatusRow,
            computer = computer,
            agentsOnComputerCount = agentsOnComputerCount,
            onOpenComputer = onOpenComputer,
            cardOrigin = cardOrigin,
            timeContext = timeContext,
            expanded = computerExpanded,
            hasMigration = hasMigration,
            onToggle = { onToggleRow(AgentProfileV2ExpandingRow.Computer) },
            migrationContent = migrationContent,
        )
        AgentProfileV2RuntimeAccordionItem(
            member = member,
            summary = summary,
            runtimeModels = runtimeModels,
            agentStatusIndicatorState = agentStatusIndicatorState,
            serverId = serverId,
            timeContext = timeContext,
            accountUsage = accountUsage,
            expanded = runtimeExpanded,
            onToggle = { onToggleRow(AgentProfileV2ExpandingRow.Runtime) },
            onEditRuntime = onEditRuntime,
        )
    }
}

@Composable
private fun AgentProfileV2ComputerAccordionItem(
    member: MemberProfile,
    summary: AgentDetailSummary?,
    isExternalAgent: Boolean,
    machineStatusRow: MembersMachineStatusRow,
    computer: ComputerSummary?,
    agentsOnComputerCount: Int,
    onOpenComputer: (() -> Unit)?,
    cardOrigin: MembersAgentCardOriginInputs,
    timeContext: RaftTimeContext,
    expanded: Boolean,
    hasMigration: Boolean,
    onToggle: () -> Unit,
    migrationContent: @Composable (computerExpanded: Boolean) -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val machineRow = machineStatusRow as? MembersMachineStatusRow.Machine
    val hasMachine = !isExternalAgent && machineRow != null
    val machineName =
        computer?.name?.takeIf { it.isNotBlank() }
            ?: summary?.machineName?.takeIf { it.isNotBlank() }
            ?: member.membersComputerName.orEmpty()
    val online = computer?.status == ComputerStatus.Online || machineRow?.online == true
    val cloudState = computer?.cloudState?.trim()?.lowercase()
    val stateLabel =
        stringResource(
            when {
                online -> Res.string.member_label_connected
                cloudState == "asleep" || machineRow?.runLabel == MembersMachineRunLabel.ComputerAsleep ->
                    Res.string.member_machine_run_computer_asleep
                cloudState == "waking" || machineRow?.runLabel == MembersMachineRunLabel.ComputerWaking ->
                    Res.string.member_machine_run_computer_waking
                else -> Res.string.member_label_offline
            }
        )
    val platformName = remember(computer?.os) { agentProfileV2ComputerPlatformName(computer?.os) }
    val versionText =
        if (online && machineRow != null) {
            val formatted = membersAgentComputerVersionText(machineRow.runLabel)
            formatted.takeIf { it.isNotBlank() && it != "—" }
        } else {
            null
        }
    val hasFacts = isExternalAgent || hasMachine
    val expandable = hasFacts || hasMigration

    RaftListRow(
        title = stringResource(Res.string.member_label_computer),
        variant = RaftListRowVariant.Plain,
        onClick = if (expandable) onToggle else null,
        divider = false,
        leading = { RaftComputersIcon(RaftLucideIconName.Laptop, size = LocalRaftListRowIconSize.current) },
        subtitleContent = {
            val inks = LocalRaftListRowInks.current
            val inkColor = inks?.ink3 ?: colors.foregroundHint
            when {
                isExternalAgent ->
                    RaftText(
                        text = stringResource(Res.string.profile_preview_external_runtime),
                        style = typography.caption,
                        color = inkColor,
                    )
                hasMachine && machineName.isNotBlank() ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftStatusDot(
                            presence = if (online) RaftPresence.Online else RaftPresence.Offline,
                            size = RaftStatusSize.Sm,
                            contentDescription = stateLabel,
                        )
                        RaftText(
                            text = machineName,
                            style = typography.caption,
                            color = inkColor,
                            softWrap = true,
                        )
                    }
                machineStatusRow is MembersMachineStatusRow.Loading -> Unit
                else ->
                    RaftText(
                        text = stringResource(Res.string.member_machine_no_computer_assigned),
                        style = typography.caption,
                        color = inkColor,
                    )
            }
        },
        trailing =
            if (expandable) {
                {
                    RaftGlyphIcon(
                        glyph = if (expanded) RaftGlyph.ChevronDown else RaftGlyph.ChevronRight,
                        size = 16.dp,
                        color = colors.foregroundHint,
                    )
                }
            } else {
                null
            },
        modifier =
            Modifier
                .testTag("agent-profile-row-computer")
                .then(
                    if (expandable) {
                        Modifier.semantics {
                            if (expanded) collapse { onToggle(); true } else expand { onToggle(); true }
                        }
                    } else {
                        Modifier
                    }
                ),
    )

    if (expanded && hasFacts) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = AgentProfileV2PanelInsetStart,
                        end = AgentProfileV2PanelInsetEnd,
                        bottom = 14.dp,
                    )
                    .testTag("agent-profile-computer-panel"),
        ) {
            if (isExternalAgent) {
                RaftDescriptionList(Modifier.fillMaxWidth(), RaftDescriptionListDirection.Horizontal) {
                    MembersAgentCardOriginRow(
                        agentId = member.id,
                        agentName = summary?.name ?: member.handle.removePrefix("@"),
                        origin = summary?.cardOrigin,
                        memberById = cardOrigin.memberById,
                        cancelLogin = cardOrigin.cancelLogin,
                        timeContext = timeContext,
                    )
                }
            } else if (hasMachine) {
                RaftDescriptionList(Modifier.fillMaxWidth(), RaftDescriptionListDirection.Horizontal) {
                    MembersAgentInfoField(label = stringResource(Res.string.agent_profile_v2_computer_status)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("agent-computer-connection"),
                        ) {
                            RaftStatusDot(
                                presence = if (online) RaftPresence.Online else RaftPresence.Offline,
                                size = RaftStatusSize.Sm,
                            )
                            RaftText(
                                text = stateLabel,
                                style = membersInfoValueStyle(),
                                color = colors.foreground,
                            )
                        }
                    }
                    if (platformName != null) {
                        MembersAgentInfoField(label = stringResource(Res.string.agent_profile_v2_computer_system)) {
                            RaftText(
                                text = platformName,
                                style = membersInfoValueStyle(mono = true),
                                color = colors.foreground,
                                modifier = Modifier.testTag("agent-computer-system"),
                            )
                        }
                    }
                    if (versionText != null) {
                        MembersAgentInfoField(
                            label = stringResource(Res.string.agent_profile_v2_computer_version),
                            copyText = versionText,
                        ) {
                            RaftText(
                                text = versionText,
                                style = membersInfoValueStyle(mono = true),
                                color = colors.foreground,
                                modifier = Modifier.testTag("agent-computer-version"),
                            )
                        }
                    }
                    MembersAgentInfoField(label = stringResource(Res.string.agent_profile_v2_computer_agents)) {
                        RaftText(
                            text = agentsOnComputerCount.toString(),
                            style = membersInfoValueStyle(),
                            color = colors.foreground,
                            modifier = Modifier.testTag("agent-computer-agents"),
                        )
                    }
                }
                if (onOpenComputer != null && machineName.isNotBlank()) {
                    RaftTextLink(
                        text = stringResource(Res.string.agent_profile_v2_computer_open, machineName),
                        onClick = onOpenComputer,
                        style = typography.callout,
                        modifier =
                            Modifier
                                .padding(top = 12.dp)
                                .testTag("agent-profile-computer-open"),
                    )
                }
            }
            if (hasMigration) {
                migrationContent(true)
            }
        }
    } else if (hasMigration) {
        // Keep migration section mounted while collapsed so Actions -> Move can open its dialog directly.
        migrationContent(expanded)
    }
}

@Composable
private fun AgentProfileV2RuntimeAccordionItem(
    member: MemberProfile,
    summary: AgentDetailSummary?,
    runtimeModels: MembersAgentRuntimeModelInputs,
    agentStatusIndicatorState: RaftAgentStatusIndicatorState?,
    serverId: String?,
    timeContext: RaftTimeContext,
    accountUsage: AgentProfileV2AccountUsage,
    expanded: Boolean,
    onToggle: () -> Unit,
    onEditRuntime: (() -> Unit)?,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    EnsureServerModelLabelCatalog(serverId)
    RaftModelLabelCatalogs.observeCatalog(serverId)
    RaftRuntimeCatalogNames.observeCatalog(serverId)

    val resolution = summary.toMembersRuntimeConfigResolution()
    val runtimeConfig = (resolution as? MembersAgentRuntimeConfigResolution.Content)?.config
    val runtimeId = runtimeConfig?.runtime ?: summary?.runtime?.trim()?.takeIf { it.isNotEmpty() }
    val deprecated = runtimeId?.let { observeRuntimeCatalogIsDeprecated(it, serverId) } ?: false
    val runtimeLabel = runtimeId?.let { runtimeLabelWithStatus(it, serverId, deprecated = deprecated) }
    val modelId = runtimeConfig?.toMembersRuntimeModelValue().orEmpty()
    val runtimeModelsCatalog = runtimeId?.let { runtimeModels.agentRuntimeModelsByRuntime[it] }
    val modelLabel =
        if (runtimeId != null && modelId.isNotBlank()) {
            membersAgentRuntimeModelDisplayLabel(
                runtimeId = runtimeId,
                modelId = modelId,
                runtimeModelsCatalog = runtimeModelsCatalog,
                serverId = serverId,
                machineId = summary?.machineId,
            )
        } else {
            null
        }
    val displayedReasoning =
        if (runtimeConfig != null && runtimeId != null) {
            val resolvedEffort =
                membersResolveDisplayedReasoningEffort(
                    configuredReasoningEffort = runtimeConfig.reasoningEffort,
                    status = agentStatusIndicatorState?.status,
                    appliedReasoningEffort = agentStatusIndicatorState?.appliedReasoningEffort,
                )
            membersReasoningEffortDisplayLabel(runtimeId, resolvedEffort)?.localized()
        } else {
            null
        }
    val warn = accountUsage is AgentProfileV2AccountUsage.Windows && accountUsage.warn

    RaftListRow(
        title = stringResource(Res.string.agent_profile_v2_row_runtime),
        variant = RaftListRowVariant.Plain,
        onClick = onToggle,
        divider = true,
        leading = { RaftComputersIcon(RaftLucideIconName.Cpu, size = LocalRaftListRowIconSize.current) },
        trailing = {
            if (runtimeLabel != null) {
                RaftText(
                    text = runtimeLabel,
                    style = typography.callout,
                    color = if (warn) colors.warningStrong else colors.foregroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .padding(end = 6.dp)
                            .testTag("agent-profile-runtime-value"),
                )
            }
            RaftGlyphIcon(
                glyph = if (expanded) RaftGlyph.ChevronDown else RaftGlyph.ChevronRight,
                size = 16.dp,
                color = colors.foregroundHint,
            )
        },
        modifier =
            Modifier
                .testTag("agent-profile-row-runtime")
                .semantics {
                    if (expanded) collapse { onToggle(); true } else expand { onToggle(); true }
                },
    )

    if (expanded) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = AgentProfileV2PanelInsetStart,
                        end = AgentProfileV2PanelInsetEnd,
                        bottom = 14.dp,
                    )
                    .testTag("agent-profile-runtime-panel"),
        ) {
            RaftDescriptionList(Modifier.fillMaxWidth(), RaftDescriptionListDirection.Horizontal) {
                if (runtimeLabel != null) {
                    MembersAgentInfoField(label = stringResource(Res.string.member_label_runtime)) {
                        RaftText(
                            text = runtimeLabel,
                            style = membersInfoValueStyle(),
                            color = colors.foreground,
                        )
                    }
                }
                if (modelLabel != null) {
                    MembersAgentInfoField(label = stringResource(Res.string.member_label_model), copyText = modelLabel) {
                        RaftText(
                            text = modelLabel,
                            style = membersInfoValueStyle(mono = true),
                            color = colors.foreground,
                        )
                    }
                }
                if (displayedReasoning != null) {
                    MembersAgentInfoField(label = stringResource(Res.string.member_label_reasoning)) {
                        RaftText(
                            text = displayedReasoning,
                            style = membersInfoValueStyle(),
                            color = colors.foreground,
                        )
                    }
                }
            }

            if (accountUsage !is AgentProfileV2AccountUsage.None) {
                AgentProfileV2AccountSection(
                    accountUsage = accountUsage,
                    timeContext = timeContext,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }

            if (onEditRuntime != null) {
                RaftButton(
                    text = stringResource(Res.string.agent_profile_v2_runtime_change),
                    onClick = onEditRuntime,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier =
                        Modifier
                            .padding(top = 12.dp)
                            .testTag("agent-profile-runtime-change"),
                )
            }
        }
    }
}

@Composable
private fun AgentProfileV2AccountSection(
    accountUsage: AgentProfileV2AccountUsage,
    timeContext: RaftTimeContext,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier = modifier.fillMaxWidth().testTag("agent-profile-account"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RaftSectionEyebrow(text = stringResource(Res.string.settings_account_title))
        when (accountUsage) {
            AgentProfileV2AccountUsage.None -> Unit
            AgentProfileV2AccountUsage.SignedOut ->
                RaftText(
                    text = stringResource(Res.string.settings_computers_runtime_auth_not_signed_in),
                    style = typography.callout,
                    color = colors.foreground,
                )
            is AgentProfileV2AccountUsage.Windows -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    accountUsage.windows.forEach { window ->
                        val valueText = agentProfileV2UsageWindowValueText(window, timeContext)
                            ?: stringResource(Res.string.settings_computers_runtime_usage_parse_unavailable)
                        val windowWarns = agentProfileV2AccountUsageWarns(listOf(window))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("agent-profile-account-window"),
                        ) {
                            RaftText(
                                text = "${window.label} ·",
                                style = typography.callout,
                                color = colors.foregroundHint,
                            )
                            RaftText(
                                text = valueText,
                                style = typography.callout,
                                color = if (windowWarns) colors.warningStrong else colors.foreground,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Formats one account usage window into the usage cell's words (web `usageWindowValueText.ts`,
 * e.g. `"40% used · resets in 3h"`, `"Used up · resets Mon"`). Returns null for `Unavailable`.
 */
@Composable
internal fun agentProfileV2UsageWindowValueText(
    window: RuntimeAccountUsageWindow,
    timeContext: RaftTimeContext,
): String? {
    if (window.status == RuntimeAccountUsageWindowStatus.Unavailable) return null
    val usedUp = agentProfileV2WindowUsedUp(window)
    val percent = if (usedUp) 100 else runtimeUsagePercentUsed(window.usedRatio ?: 0.0)
    val percentLabel = "$percent%"
    val reset =
        window.resetsAt?.takeIf(::isPlausibleUsageResetAt)?.let { resetsAt ->
            computerRuntimeUsageResetText(resetsAt, timeContext)
                ?: stringResource(Res.string.settings_computers_runtime_usage_later)
        }
    return when {
        usedUp && reset == null -> stringResource(Res.string.settings_computers_runtime_usage_window_used_up_reset_unavailable)
        usedUp -> stringResource(Res.string.settings_computers_runtime_usage_window_used_up, reset.orEmpty())
        reset == null -> stringResource(Res.string.settings_computers_rack_percent_used, percentLabel)
        else -> stringResource(Res.string.settings_computers_runtime_usage_window_used, percentLabel, reset)
    }
}
