package build.raft.app.members.profilev2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.members.reminders.ReminderRowSummary
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.RaftComputersIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentProfileUpdateRequest
import build.raft.app.data.DataResult
import build.raft.app.data.MachineCloudPause
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedAgentDetailActions
import build.raft.app.data.agentRuntimeControls
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.members.iconName
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.MembersAgentActionRow
import build.raft.app.members.MembersAgentDiagnosticActionState
import build.raft.app.members.MembersAgentProfileEditAuthority
import build.raft.app.members.MembersAgentServerRole
import build.raft.app.members.MembersAgentServerRoleDisplay
import build.raft.app.members.MembersAgentServerRoleSaveOutcome
import build.raft.app.members.MembersRaftAvatar
import build.raft.app.members.RaftAppBotIdentity
import build.raft.app.members.RaftManagedByAppRowValue
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.appBotIdentityOrNull
import build.raft.app.members.localizedBusyLabel
import build.raft.app.members.localizedLabel
import build.raft.app.members.membersAgentDisplayServerRole
import build.raft.app.members.membersAgentProfileActionRisk
import build.raft.app.members.membersAgentServerRoleSaveOutcome
import build.raft.app.members.membersFormattedPermissionError
import build.raft.app.members.membersFormattedScreenError
import build.raft.app.members.membersLocalizedCreatedDateOrNull
import build.raft.app.members.membersRoleDisplayName
import build.raft.app.members.membersRowAgentOnline
import build.raft.app.members.membersStringTemplate
import build.raft.app.members.toStrictMemberProfile
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftListRowIconSize
import build.raft.designsystem.components.LocalRaftListRowInks
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftRiskTone
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.components.rememberRaftSaveStatus
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Grouped rows for Agent Profile v2 (web `AgentProfileRows.tsx`, slock #19341/#19358/#19365/#19389):
 * 1. `Runs on` (when [runsOnCard] != null)
 * 2. `Works in` (Channels & DMs, Reminders, Workspace, Skills, Apps, Usage)
 * 3. `About` (From, Managed by app / inline Role selector / read-only Role, Creator, Created)
 * 4. Actions card (no heading, managers only: optional Update official identity, Move, Stop,
 *    Restart / reset, optional Pause assistant, Copy diagnostic info, Report issue, Archive).
 */
@Composable
internal fun AgentProfileV2Rows(
    member: MemberProfile,
    detail: AgentDetailSnapshot?,
    summary: AgentDetailSummary?,
    pages: Set<AgentProfileV2Page>,
    bounded: Boolean,
    deleted: Boolean,
    appManaged: Boolean,
    remoteServerName: String?,
    canEditRole: Boolean,
    editAuthority: MembersAgentProfileEditAuthority?,
    agentDetailActions: SharedAgentDetailActions?,
    onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)?,
    onApplyAgentProfileResult: (MemberProfile) -> Unit,
    onOpenPage: (AgentProfileV2Page) -> Unit,
    onOpenManagedApp: (() -> Unit)?,
    onOpenCreatorProfile: ((MemberProfile) -> Unit)?,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    timeContext: RaftTimeContext,
    chatCount: Int?,
    reminderSummary: ReminderRowSummary?,
    skillsCount: Int?,
    appsCount: Int?,
    usageShown: Boolean,
    usageValue: String?,
    runsOnCard: (@Composable () -> Unit)?,
    actionsCard: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val worksInVisible =
        AgentProfileV2Page.Chat in pages ||
            AgentProfileV2Page.Reminders in pages ||
            AgentProfileV2Page.Workspace in pages ||
            AgentProfileV2Page.Skills in pages ||
            AgentProfileV2Page.Integrations in pages ||
            usageShown
    val aboutVisible = !bounded || !remoteServerName.isNullOrBlank()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (runsOnCard != null) {
            AgentProfileV2Group(
                title = stringResource(Res.string.agent_profile_v2_group_runs_on),
                testTag = "agent-profile-group-runs-on",
            ) {
                runsOnCard()
            }
        }

        if (worksInVisible) {
            AgentProfileV2WorksInGroup(
                pages = pages,
                chatCount = chatCount,
                reminderSummary = reminderSummary,
                skillsCount = skillsCount,
                appsCount = appsCount,
                usageShown = usageShown,
                usageValue = usageValue,
                onOpenPage = onOpenPage,
            )
        }

        if (aboutVisible) {
            AgentProfileV2AboutGroup(
                member = member,
                summary = summary,
                bounded = bounded,
                deleted = deleted,
                appManaged = appManaged,
                remoteServerName = remoteServerName,
                canEditRole = canEditRole,
                editAuthority = editAuthority,
                agentDetailActions = agentDetailActions,
                onUpdateAgentProfile = onUpdateAgentProfile,
                onApplyAgentProfileResult = onApplyAgentProfileResult,
                onOpenManagedApp = onOpenManagedApp,
                onOpenCreatorProfile = onOpenCreatorProfile,
                memberAvatarResolver = memberAvatarResolver,
                timeContext = timeContext,
            )
        }

        actionsCard?.invoke()
    }
}

@Composable
private fun AgentProfileV2Group(
    title: String,
    testTag: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftSectionEyebrow(
            text = title,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        content()
    }
}

@Composable
internal fun AgentProfileV2WorksInGroup(
    pages: Set<AgentProfileV2Page>,
    chatCount: Int?,
    reminderSummary: ReminderRowSummary?,
    skillsCount: Int?,
    appsCount: Int?,
    usageShown: Boolean,
    usageValue: String?,
    onOpenPage: (AgentProfileV2Page) -> Unit,
) {
    AgentProfileV2Group(
        title = stringResource(Res.string.agent_profile_v2_group_works_in),
        testTag = "agent-profile-group-works-in",
    ) {
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            var hasRow = false
            if (AgentProfileV2Page.Chat in pages) {
                AgentProfileV2NavRow(
                    icon = RaftLucideIconName.Hash,
                    title = stringResource(Res.string.agent_profile_v2_row_chats),
                    value = chatCount?.toString(),
                    divider = hasRow,
                    testTag = "agent-profile-row-chat",
                    onClick = { onOpenPage(AgentProfileV2Page.Chat) },
                )
                hasRow = true
            }
            if (AgentProfileV2Page.Reminders in pages) {
                if (reminderSummary != null && reminderSummary.needsLook) {
                    val warningLabel = stringResource(Res.string.agent_reminder_runs_row_needs_look)
                    RaftListRow(
                        title = stringResource(Res.string.member_tab_reminders),
                        variant = RaftListRowVariant.Plain,
                        onClick = { onOpenPage(AgentProfileV2Page.Reminders) },
                        divider = hasRow,
                        leading = { RaftComputersIcon(RaftLucideIconName.AlarmClock, size = LocalRaftListRowIconSize.current) },
                        trailing = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.testTag("agent-profile-row-reminders-warning"),
                            ) {
                                RaftStatusDot(
                                    variant = RaftStatusVariant.Warning,
                                    size = RaftStatusSize.Sm,
                                    contentDescription = warningLabel,
                                )
                                RaftText(
                                    text = reminderSummary.count.toString(),
                                    style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                                    color = RaftTheme.colors.warningStrong,
                                    maxLines = 1,
                                )
                            }
                            RaftListRowChevron()
                        },
                        modifier = Modifier.testTag("agent-profile-row-reminders"),
                    )
                } else {
                    AgentProfileV2NavRow(
                        icon = RaftLucideIconName.AlarmClock,
                        title = stringResource(Res.string.member_tab_reminders),
                        value = reminderSummary?.count?.toString(),
                        divider = hasRow,
                        testTag = "agent-profile-row-reminders",
                        onClick = { onOpenPage(AgentProfileV2Page.Reminders) },
                    )
                }
                hasRow = true
            }
            if (AgentProfileV2Page.Workspace in pages) {
                // Workspace has no trailing value, only its chevron (web #triage:#896).
                AgentProfileV2NavRow(
                    icon = RaftLucideIconName.FolderOpen,
                    title = stringResource(Res.string.member_section_workspace),
                    value = null,
                    divider = hasRow,
                    testTag = "agent-profile-row-workspace",
                    onClick = { onOpenPage(AgentProfileV2Page.Workspace) },
                )
                hasRow = true
            }
            if (AgentProfileV2Page.Skills in pages) {
                AgentProfileV2NavRow(
                    icon = RaftLucideIconName.Blocks,
                    title = stringResource(Res.string.member_section_skills),
                    value = skillsCount?.toString(),
                    divider = hasRow,
                    testTag = "agent-profile-row-skills",
                    onClick = { onOpenPage(AgentProfileV2Page.Skills) },
                )
                hasRow = true
            }
            if (AgentProfileV2Page.Integrations in pages) {
                AgentProfileV2NavRow(
                    icon = RaftLucideIconName.AppWindow,
                    title = stringResource(Res.string.member_section_connected_apps),
                    value = appsCount?.toString(),
                    divider = hasRow,
                    testTag = "agent-profile-row-integrations",
                    onClick = { onOpenPage(AgentProfileV2Page.Integrations) },
                )
                hasRow = true
            }
            if (usageShown) {
                AgentProfileV2NavRow(
                    icon = RaftLucideIconName.ChartColumn,
                    title = stringResource(Res.string.member_tab_usage),
                    value = usageValue,
                    divider = hasRow,
                    testTag = "agent-profile-row-usage",
                    onClick = { onOpenPage(AgentProfileV2Page.Usage) },
                )
            }
        }
    }
}

@Composable
private fun AgentProfileV2NavRow(
    icon: RaftLucideIconName,
    title: String,
    value: String?,
    divider: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        onClick = onClick,
        divider = divider,
        leading = { RaftComputersIcon(icon, size = LocalRaftListRowIconSize.current) },
        trailing = {
            if (value != null) {
                RaftListRowValue(text = value)
            }
            RaftListRowChevron()
        },
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
private fun AgentProfileV2AboutGroup(
    member: MemberProfile,
    summary: AgentDetailSummary?,
    bounded: Boolean,
    deleted: Boolean,
    appManaged: Boolean,
    remoteServerName: String?,
    canEditRole: Boolean,
    editAuthority: MembersAgentProfileEditAuthority?,
    agentDetailActions: SharedAgentDetailActions?,
    onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)?,
    onApplyAgentProfileResult: (MemberProfile) -> Unit,
    onOpenManagedApp: (() -> Unit)?,
    onOpenCreatorProfile: ((MemberProfile) -> Unit)?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    timeContext: RaftTimeContext,
) {
    val roleDisplay = membersAgentDisplayServerRole(member.serverRole, summary?.serverRole, deleted = deleted)
    val knownRole = (roleDisplay as? MembersAgentServerRoleDisplay.Known)?.role
    val roleLabel =
        when (roleDisplay) {
            is MembersAgentServerRoleDisplay.Known -> roleDisplay.role.localizedLabel()
            is MembersAgentServerRoleDisplay.Unrecognized -> roleDisplay.rawName.membersRoleDisplayName()
            MembersAgentServerRoleDisplay.Hidden -> null
        }
    val appBotIdentity =
        member.appBotIdentityOrNull()
            ?: summary?.managedByAppInstallId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                RaftAppBotIdentity(
                    handle = member.handle,
                    appName = summary.managedByAppName?.trim()?.takeIf { it.isNotEmpty() },
                    removed = !summary.deletedAt.isNullOrBlank() || member.inMemberLists == false,
                    appClientId = summary.managedByAppClientId?.trim()?.takeIf { it.isNotEmpty() },
                    appLogoUrl = summary.managedByAppLogoUrl?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
    val creatorProfile = summary?.creator?.toStrictMemberProfile()
    val createdDate = summary?.createdAt.membersLocalizedCreatedDateOrNull(timeContext)

    AgentProfileV2Group(
        title = stringResource(Res.string.agent_profile_v2_group_about),
        testTag = "agent-profile-group-about",
    ) {
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            var hasRow = false
            if (!remoteServerName.isNullOrBlank()) {
                RaftListRow(
                    title = stringResource(Res.string.member_section_from),
                    variant = RaftListRowVariant.Plain,
                    divider = hasRow,
                    leading = { RaftComputersIcon(RaftLucideIconName.Globe, size = LocalRaftListRowIconSize.current) },
                    trailing = { RaftListRowValue(text = remoteServerName) },
                    modifier = Modifier.testTag("agent-profile-row-from"),
                )
                hasRow = true
            }
            if (!bounded) {
                when {
                    appManaged && appBotIdentity != null -> {
                        val botStatus =
                            (summary?.managedByAppBotStatusText ?: member.managedByAppBotStatusText)
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                        RaftListRow(
                            title = stringResource(Res.string.profile_preview_managed_by_app),
                            description = botStatus,
                            variant = RaftListRowVariant.Plain,
                            divider = hasRow,
                            leading = { RaftComputersIcon(RaftLucideIconName.AppWindow, size = LocalRaftListRowIconSize.current) },
                            trailing = {
                                RaftManagedByAppRowValue(
                                    identity = appBotIdentity,
                                    onOpenManagedApp = onOpenManagedApp,
                                )
                            },
                            modifier = Modifier.testTag("agent-profile-row-managed-by-app"),
                        )
                        hasRow = true
                    }
                    canEditRole && knownRole != null -> {
                        AgentProfileV2RoleSelectRow(
                            member = member,
                            currentRole = knownRole,
                            editAuthority = editAuthority,
                            agentDetailActions = agentDetailActions,
                            onUpdateAgentProfile = onUpdateAgentProfile,
                            onApplyAgentProfileResult = onApplyAgentProfileResult,
                            divider = hasRow,
                        )
                        hasRow = true
                    }
                    roleLabel != null -> {
                        RaftListRow(
                            title = stringResource(Res.string.member_label_role),
                            variant = RaftListRowVariant.Plain,
                            divider = hasRow,
                            leading = { RaftComputersIcon(RaftLucideIconName.Shield, size = LocalRaftListRowIconSize.current) },
                            trailing = { RaftListRowValue(text = roleLabel) },
                            modifier = Modifier.testTag("agent-profile-row-role"),
                        )
                        hasRow = true
                    }
                }
                if (!appManaged) {
                    val colors = RaftTheme.colors
                    val typography = RaftTheme.typography
                    RaftListRow(
                        title = stringResource(Res.string.member_label_creator),
                        variant = RaftListRowVariant.Plain,
                        onClick = if (creatorProfile != null && onOpenCreatorProfile != null) ({ onOpenCreatorProfile(creatorProfile) }) else null,
                        divider = hasRow,
                        leading = { RaftComputersIcon(RaftLucideIconName.User, size = LocalRaftListRowIconSize.current) },
                        trailing = {
                            val inkColor = LocalRaftListRowInks.current?.ink3 ?: colors.foregroundHint
                            if (creatorProfile != null) {
                                Row(
                                    modifier = Modifier.widthIn(max = 180.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MembersRaftAvatar(
                                        member = creatorProfile,
                                        size = RaftAvatarSize.Xs,
                                        memberAvatarResolver = memberAvatarResolver,
                                    )
                                    RaftText(
                                        text = creatorProfile.displayName,
                                        style = typography.subhead,
                                        color = inkColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (onOpenCreatorProfile != null) {
                                    RaftListRowChevron()
                                }
                            } else {
                                RaftListRowValue(text = stringResource(Res.string.member_state_no_creator_assigned))
                            }
                        },
                        modifier = Modifier.testTag("agent-profile-row-creator"),
                    )
                    hasRow = true
                }
                if (createdDate != null) {
                    RaftListRow(
                        title = stringResource(Res.string.member_label_created),
                        variant = RaftListRowVariant.Plain,
                        divider = hasRow,
                        leading = { RaftComputersIcon(RaftLucideIconName.Calendar, size = LocalRaftListRowIconSize.current) },
                        trailing = { RaftListRowValue(text = createdDate) },
                        modifier = Modifier.testTag("agent-profile-row-created"),
                    )
                }
            }
        }
    }
}

/**
 * In-row Role selector (web `RoleSelectRow`, slock #19358): saves immediately on selection via
 * `AgentProfileUpdateRequest(includeServerRole = true)`, keeps trigger enabled while saving,
 * and reports any refusal via [RaftListRow]'s `saveStatus` under the title.
 */
@Composable
private fun AgentProfileV2RoleSelectRow(
    member: MemberProfile,
    currentRole: MembersAgentServerRole,
    editAuthority: MembersAgentProfileEditAuthority?,
    agentDetailActions: SharedAgentDetailActions?,
    onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)?,
    onApplyAgentProfileResult: (MemberProfile) -> Unit,
    divider: Boolean,
) {
    val scope = rememberCoroutineScope()
    val errorStrings = localizedErrorPresentationStrings()
    val saveStatus = rememberRaftSaveStatus()
    val roleLabel = stringResource(Res.string.member_label_role)
    val permissionErrorTemplate = membersStringTemplate(Res.string.member_error_permission)
    val saveErrorTemplate = membersStringTemplate(Res.string.member_error_save)
    val emptyResponseMessage = stringResource(Res.string.member_error_empty_response)
    val roleUpdateUnconfirmedMessage = stringResource(Res.string.member_error_role_update_unconfirmed)

    var expanded by remember(member.id.value) { mutableStateOf(false) }
    var saveGeneration by remember(member.id.value) { mutableIntStateOf(0) }
    val allRoles = MembersAgentServerRole.entries
    val roleLabels = allRoles.associateWith { it.localizedLabel() }

    fun selectRole(next: MembersAgentServerRole) {
        expanded = false
        if (next == currentRole) return
        val actions = agentDetailActions
        val callback = onUpdateAgentProfile
        val expectedServerId = editAuthority?.serverId
        if ((actions == null && callback == null) || expectedServerId == null) {
            saveStatus.failed(roleUpdateUnconfirmedMessage)
            return
        }
        val gen = ++saveGeneration
        saveStatus.saving()
        scope.launch {
            val request =
                AgentProfileUpdateRequest(
                    agentId = member.id,
                    displayName = member.displayName,
                    description = member.description?.takeIf { it.isNotBlank() },
                    serverRole = next.wireValue,
                    includeServerRole = true,
                )
            val result =
                try {
                    if (actions != null) actions.updateAgentProfile(request) else requireNotNull(callback).invoke(request)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError("agent_server_role_save_failed"))
                }
            if (saveGeneration != gen) return@launch
            when (result) {
                is DataResult.Content -> {
                    when (result.membersAgentServerRoleSaveOutcome(member.id, expectedServerId, next)) {
                        MembersAgentServerRoleSaveOutcome.Success -> {
                            saveStatus.saved()
                            onApplyAgentProfileResult(result.data)
                        }
                        else -> saveStatus.failed(roleUpdateUnconfirmedMessage)
                    }
                }
                is DataResult.Empty -> saveStatus.failed(emptyResponseMessage)
                is DataResult.NoPermission ->
                    saveStatus.failed(membersFormattedPermissionError(permissionErrorTemplate, result.blocker, errorStrings))
                is DataResult.Error ->
                    saveStatus.failed(membersFormattedScreenError(saveErrorTemplate, result.error, errorStrings))
            }
        }
    }

    RaftListRow(
        title = roleLabel,
        variant = RaftListRowVariant.Plain,
        divider = divider,
        saveStatus = saveStatus.state,
        leading = { RaftComputersIcon(RaftLucideIconName.Shield, size = LocalRaftListRowIconSize.current) },
        trailing = {
            Box {
                RaftSelectTrigger(
                    value = roleLabels.getValue(currentRole),
                    onClick = { expanded = !expanded },
                    label = roleLabel,
                    expanded = expanded,
                    onCollapse = { expanded = false },
                    fit = true,
                    fitLabels = roleLabels.values.toList(),
                    modifier = Modifier.testTag("agent-profile-role-select"),
                )
                RaftDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    alignEnd = true,
                ) {
                    allRoles.forEach { roleOption ->
                        RaftMenuItem(
                            text = roleLabels.getValue(roleOption),
                            checked = roleOption == currentRole,
                            onClick = { selectRole(roleOption) },
                            modifier = Modifier.testTag("agent-profile-role-option-${roleOption.wireValue}"),
                        )
                    }
                }
            }
        },
        modifier = Modifier.testTag("agent-profile-row-role"),
    )
}

/**
 * Actions card at the end of grouped Agent Profile v2 (web `AgentActionRows` with `offerStart = false`,
 * slock #19358/#19365/#19389): no heading, Archive agent alone is danger-red.
 * Start is offered in the Now card instead of here.
 */
@Composable
internal fun AgentProfileV2ActionsGroup(
    canManage: Boolean,
    deleted: Boolean,
    appManaged: Boolean,
    isExternalAgent: Boolean,
    computerOffline: Boolean,
    resolvedStatus: RaftAgentStatusIndicatorState?,
    lifecycleInFlight: String?,
    diagnosticActionState: MembersAgentDiagnosticActionState?,
    reportIssueOffered: Boolean,
    onUpdateOfficialIdentity: (() -> Unit)? = null,
    onMove: (() -> Unit)? = null,
    onMoveToServer: (() -> Unit)? = null,
    onPauseAssistant: (() -> Unit)? = null,
    pauseAssistantBusy: Boolean = false,
    onRunLifecycleAction: (MembersAgentLifecycleAction) -> Unit,
    onOpenRestartReset: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onReportIssue: () -> Unit,
    modifier: Modifier = Modifier,
    cloudPause: MachineCloudPause? = null,
    stoppedByPerson: Boolean = false,
) {
    val showManagerActions = canManage && !deleted && !appManaged
    val showPauseOnly = !showManagerActions && onPauseAssistant != null && !deleted && !appManaged
    if (!showManagerActions && !showPauseOnly) return

    val controls =
        agentRuntimeControls(
            canControl = showManagerActions && !isExternalAgent,
            canStop = showManagerActions && !isExternalAgent,
            online = membersRowAgentOnline(resolvedStatus?.status),
            computerOffline = computerOffline,
            stoppedByPerson = stoppedByPerson,
            cloudPause = cloudPause,
        )
    // Web offerStart = false: only Stop is shown here; Start sits in the Now card.
    val showStop = controls.stop
    val showRestartReset = controls.restartReset
    val copyState = diagnosticActionState?.takeIf { it.actionKey == "copy" }
    val reportState = diagnosticActionState?.takeIf { it.actionKey == "report" }
    val diagnosticBusy = diagnosticActionState?.inProgress == true

    RaftListRowGroup(modifier = modifier.fillMaxWidth().testTag("agent-actions-group")) {
        var hasRow = false
        if (showManagerActions && onUpdateOfficialIdentity != null) {
            MembersAgentActionRow(
                testTag = "agent-update-identity-action",
                label = stringResource(Res.string.agent_profile_v2_update_official_identity),
                iconName = RaftLucideIconName.BadgeInfo,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = null,
                onClick = onUpdateOfficialIdentity,
            )
            hasRow = true
        }
        if (showManagerActions && onMove != null) {
            MembersAgentActionRow(
                testTag = "agent-move-action",
                label = stringResource(Res.string.agent_migration_detail_start_migration),
                iconName = RaftLucideIconName.ArrowLeftRight,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = null,
                onClick = onMove,
            )
            hasRow = true
        }
        if (showManagerActions && onMoveToServer != null) {
            MembersAgentActionRow(
                testTag = "agent-server-move-action",
                label = stringResource(Res.string.agent_server_move_title),
                iconName = RaftLucideIconName.Server,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = null,
                onClick = onMoveToServer,
            )
            hasRow = true
        }
        if (showStop) {
            val stopBusy = lifecycleInFlight == MembersAgentLifecycleAction.Stop.actionKey
            MembersAgentActionRow(
                testTag = "agent-stop-action",
                label =
                    if (stopBusy) {
                        MembersAgentLifecycleAction.Stop.localizedBusyLabel()
                    } else {
                        stringResource(Res.string.member_action_stop_agent)
                    },
                iconName = MembersAgentLifecycleAction.Stop.iconName,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = membersAgentProfileActionRisk(MembersAgentLifecycleAction.Stop),
                onClick = { onRunLifecycleAction(MembersAgentLifecycleAction.Stop) },
            )
            hasRow = true
        }
        if (showRestartReset) {
            MembersAgentActionRow(
                testTag = "agent-restart-reset-action",
                label = stringResource(Res.string.member_label_restart_reset),
                iconName = RaftLucideIconName.RotateCcw,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = membersAgentProfileActionRisk(MembersAgentLifecycleAction.Restart),
                onClick = onOpenRestartReset,
            )
            hasRow = true
        }
        if (onPauseAssistant != null && !deleted && !appManaged) {
            MembersAgentActionRow(
                testTag = "agent-pause-assistant-action",
                label = stringResource(Res.string.assistant_pause_action),
                iconName = RaftLucideIconName.Pause,
                enabled = !pauseAssistantBusy && lifecycleInFlight == null,
                divider = hasRow,
                risk = null,
                onClick = onPauseAssistant,
            )
            hasRow = true
        }
        if (showManagerActions) {
            MembersAgentActionRow(
                testTag = "agent-copy-diagnostic-action",
                label = copyState?.successLabel ?: stringResource(Res.string.member_action_copy_diagnostic_info),
                iconName = if (copyState?.successLabel != null) RaftLucideIconName.Check else RaftLucideIconName.Copy,
                enabled = !diagnosticBusy,
                divider = hasRow,
                risk = null,
                onClick = onCopyDiagnostics,
            )
            hasRow = true
            if (reportIssueOffered) {
                MembersAgentActionRow(
                    testTag = "agent-report-issue-action",
                    label =
                        if (reportState?.inProgress == true) {
                            stringResource(Res.string.member_action_reporting)
                        } else {
                            stringResource(Res.string.member_action_report_issue)
                        },
                    iconName = RaftLucideIconName.Bug,
                    enabled = !diagnosticBusy,
                    divider = hasRow,
                    risk = null,
                    onClick = onReportIssue,
                )
                hasRow = true
            }
            MembersAgentActionRow(
                testTag = "agent-archive-button",
                label =
                    if (lifecycleInFlight == MembersAgentLifecycleAction.Delete.actionKey) {
                        stringResource(Res.string.member_action_deleting)
                    } else {
                        stringResource(Res.string.member_action_delete_agent)
                    },
                iconName = RaftLucideIconName.Archive,
                enabled = lifecycleInFlight == null,
                divider = hasRow,
                risk = RaftRiskTone.Danger,
                onClick = { onRunLifecycleAction(MembersAgentLifecycleAction.Delete) },
            )
        }
    }
}
