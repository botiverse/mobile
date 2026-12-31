package build.raft.app.members

import build.raft.app.agentLoungeTitle
import build.raft.app.agentLoungeTitleNow
import build.raft.app.data.AgentBlockedState
import build.raft.app.data.ComputerAccessRevokedErrorCode
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.assistant.AssistantOwnerSection
import build.raft.app.resources.*
import build.raft.app.settings.observe
import build.raft.app.thread.dispatch
import build.raft.app.thread.icon
import build.raft.app.thread.localizedLabel
import build.raft.app.thread.threadChannelHeaderIcon
import build.raft.app.thread.toRaftTimeCapabilities
import build.raft.app.toRaftTimeCapabilities
import build.raft.app.traceId
import build.raft.app.userFacingErrorCodeMessage
import build.raft.app.userFacingMessage
import build.raft.app.withRaftFontWeight
import build.raft.app.withRuntimePreferences
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import build.raft.app.markdown.markdownToPreviewText
import build.raft.app.members.localizedLabel
import build.raft.app.components.RaftIconSpinner
import build.raft.app.components.raftCardSurface
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCardVariant
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.app.data.agentRuntimeHasSubagents
import build.raft.app.data.AgentAppGrantsRevokeIntent
import build.raft.app.data.AgentAppGrantsRevokeState
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.isActiveGrant
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentScopeSet
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentChannelSummary
import build.raft.app.data.AgentDmSummary
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.members.reminders.MembersAgentRemindersRunsInputs
import build.raft.app.members.reminders.ReminderRunsList
import build.raft.designsystem.components.RaftSkeleton
import build.raft.app.data.AgentSkillGroup
import build.raft.app.data.AgentSkillPathGroup
import build.raft.app.data.AgentSkillsState
import build.raft.app.data.AgentSkillSummary
import build.raft.app.data.DataResult
import build.raft.app.data.McpAgentAppView
import build.raft.app.data.McpModelAgentApp
import build.raft.app.data.isMcpAccountModelOff
import build.raft.app.data.SharedAgentDetailStore
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.RaftTimeFormatRuntime
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.SharedServerMembersState
import build.raft.app.model.MemberId
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.isExternalAgentRuntime
import build.raft.app.raftArgbHex
import build.raft.app.raftAvatarCacheIdentity
import build.raft.app.raftLogWarn
import build.raft.app.rememberLiveRaftTimeContext
import build.raft.app.model.RaftWorkspaceFileKind
import build.raft.app.model.RaftWorkspaceNode
import build.raft.app.model.RaftTimeContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.AgentLoungeIcon
import build.raft.app.LocalRaftTimeContextProvider
import build.raft.app.RaftAppAvatarSticker
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftAvatarKind
import build.raft.app.RaftColor
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftRelativeTimestampText
import build.raft.app.RaftTraceIdNote
import build.raft.app.RaftType
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import build.raft.app.data.map
import build.raft.app.fill
import build.raft.app.jointMemberConnectNames
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.localizedLabel
import build.raft.app.localizedStatusLabel
import kotlinx.coroutines.launch
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftReferenceBadge

/**
 * Web AgentSkills (embedded): `Separator`, then `px-5 py-4` holding the SectionHeader (eyebrow +
 * gray count, `mb-3`) over the Global and Workspace sub-sections (`stack-y-4`). Each sub-section
 * is its icon + label + "(n)" row (`mb-2`) over its path groups (`stack-y-4`); a path group is the
 * InlineCode path + "(n)" (`mb-2`) over one card of one-line skill rows split by hairlines.
 */
internal const val MEMBERS_AGENT_SKILLS_ERROR_TAG = "members-agent-skills-error"
internal const val MEMBERS_AGENT_SKILLS_NO_COMPUTER_TAG = "members-agent-skills-no-computer"
internal const val MEMBERS_AGENT_SKILLS_STALE_TAG = "members-agent-skills-stale"
internal const val MEMBERS_AGENT_SKILLS_RETRY_TAG = "members-agent-skills-retry"

@Composable
internal fun MembersAgentSkillsSection(
    detail: AgentDetailSnapshot?,
    skillsRetrying: Boolean = false,
    onRetrySkills: (() -> Unit)? = null,
) {
    // The owner's assistant settings come before Skills (web `AssistantOwnerSection`), emitted here
    // rather than in [MembersAgentProfileTab], whose body is shape-sensitive.
    if (detail != null && detail.summary?.deletedAt.isNullOrBlank()) MembersAgentAssistantOwnerSection(detail.agentId)
    val summary = detail?.summary
    val isExternal = summary?.isExternal == true || isExternalAgentRuntime(summary?.runtime)
    val hasNoComputer =
        detail != null &&
            summary != null &&
            summary.machineId.isNullOrBlank() &&
            !summary.computerHidden &&
            (!detail.fromSeed || isExternal)
    val skillsSnapshot = detail?.skills
    val skillsState = skillsSnapshot?.state ?: AgentSkillsState.Ok
    val groups =
        skillsSnapshot
            ?.groups
            .orEmpty()
            .filter { group -> group.paths.sumOf { it.skills.size } > 0 }
    val totalSkills = groups.sumOf { group -> group.paths.sumOf { path -> path.skills.size } }
    val colors = RaftTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        MembersProfileFullBleedDivider()
        when {
            hasNoComputer -> {
                Row(
                    modifier = Modifier.padding(top = MembersProfileSectionPaddingY),
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MembersDetailSectionTitle(stringResource(Res.string.member_section_skills))
                }
                RaftText(
                    text =
                        stringResource(
                            if (isExternal) {
                                Res.string.member_skills_no_computer
                            } else {
                                Res.string.member_skills_no_computer_assigned
                            }
                        ),
                    style = RaftTheme.typography.caption,
                    color = colors.foregroundMuted,
                    modifier =
                        Modifier
                            .padding(top = MembersProfileEyebrowGap)
                            .testTag(MEMBERS_AGENT_SKILLS_NO_COMPUTER_TAG),
                )
            }
            skillsRetrying -> {
                Row(
                    modifier = Modifier.padding(top = MembersProfileSectionPaddingY),
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MembersDetailSectionTitle(stringResource(Res.string.member_section_skills))
                }
                RaftText(
                    text = stringResource(Res.string.member_skills_loading),
                    style = RaftTheme.typography.callout,
                    color = colors.foregroundHint,
                    modifier = Modifier.padding(top = MembersProfileEyebrowGap),
                )
            }
            skillsState == AgentSkillsState.LoadFailed ||
                skillsState == AgentSkillsState.Unavailable ||
                skillsState == AgentSkillsState.ComputerOffline -> {
                Row(
                    modifier = Modifier.padding(top = MembersProfileSectionPaddingY),
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MembersDetailSectionTitle(stringResource(Res.string.member_section_skills))
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = MembersProfileEyebrowGap),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                ) {
                    RaftText(
                        text =
                            when (skillsState) {
                                AgentSkillsState.Unavailable -> stringResource(Res.string.member_skills_unavailable)
                                AgentSkillsState.ComputerOffline -> stringResource(Res.string.member_skills_computer_offline)
                                else -> stringResource(Res.string.member_skills_load_failed)
                            },
                        style = RaftTheme.typography.callout,
                        color = colors.warningStrong,
                        modifier = Modifier.testTag(MEMBERS_AGENT_SKILLS_ERROR_TAG),
                    )
                    if (onRetrySkills != null) {
                        RaftButton(
                            text = stringResource(Res.string.member_skills_retry),
                            onClick = onRetrySkills,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            leadingIcon = {
                                RaftContentLucideIcon(
                                    name = RaftLucideIconName.RefreshCw,
                                    size = 14.dp,
                                )
                            },
                            modifier = Modifier.testTag(MEMBERS_AGENT_SKILLS_RETRY_TAG),
                        )
                    }
                }
            }
            else -> {
                Row(
                    modifier = Modifier.padding(top = MembersProfileSectionPaddingY),
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MembersDetailSectionTitle(stringResource(Res.string.member_section_skills))
                    // SectionHeader count: `ml-2 font-mono text-mono-meta font-normal text-foreground-hint`.
                    RaftText(
                        text = totalSkills.toString(),
                        style = RaftTheme.typography.monoMeta,
                        color = colors.foregroundHint,
                    )
                }
                if (skillsState == AgentSkillsState.Stale) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = MembersProfileEyebrowGap)
                                .testTag(MEMBERS_AGENT_SKILLS_STALE_TAG),
                        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .width(2.dp)
                                    .height(20.dp)
                                    .background(colors.lineHairline)
                        )
                        RaftText(
                            text = stringResource(Res.string.member_skills_stale),
                            style = RaftTheme.typography.caption,
                            color = colors.foregroundMuted,
                            modifier = Modifier.weight(1f),
                        )
                        if (onRetrySkills != null) {
                            RaftButton(
                                text = stringResource(Res.string.member_skills_retry),
                                onClick = onRetrySkills,
                                variant = RaftButtonVariant.Ghost,
                                size = RaftButtonSize.Md,
                                modifier = Modifier.testTag(MEMBERS_AGENT_SKILLS_RETRY_TAG),
                            )
                        }
                    }
                }
                if (totalSkills > 0) {
                    MembersAgentDeferredSkillGroups(groups = groups, totalSkills = totalSkills)
                }
            }
        }
    }
}

@Composable
private fun MembersAgentDeferredSkillGroups(
    groups: List<AgentSkillGroup>,
    totalSkills: Int,
) {
    val renderSkillGroups =
        totalSkills <= MemberDetailMotionEagerSkillsCap || rememberMemberDetailMotionSettled()
    if (!renderSkillGroups) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = MembersProfileEyebrowGap),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
    ) {
        groups.forEach { group ->
            MembersAgentSkillSubSection(group)
        }
    }
}

private fun AgentSkillGroup.isBuiltinGroup(): Boolean = title.equals("builtin", ignoreCase = true)

private fun AgentSkillGroup.isWorkspaceGroup(): Boolean = title.equals("workspace", ignoreCase = true)

@Composable
private fun MembersAgentSkillSubSection(group: AgentSkillGroup) {
    val builtin = group.isBuiltinGroup()
    val workspace = group.isWorkspaceGroup()
    val count = group.paths.sumOf { path -> path.skills.size }
    if (count == 0) return
    Column(modifier = Modifier.fillMaxWidth()) {
        // `mb-2 flex items-center gap-1.5`: icon 14 ink-2, footnote semibold ink-2, mono "(n)" ink-3.
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = RaftAppSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftLucideIcon(
                name = when {
                    builtin -> RaftLucideIconName.Package
                    workspace -> RaftLucideIconName.FolderOpen
                    else -> RaftLucideIconName.Globe
                },
                modifier = Modifier.size(14.dp),
                color = raftArgbHex(RaftTheme.colors.foregroundMuted)
            )
            RaftText(
                text = when {
                    builtin -> stringResource(Res.string.member_skills_builtin)
                    workspace -> stringResource(Res.string.member_skills_workspace)
                    group.title.equals("global", ignoreCase = true) -> stringResource(Res.string.member_skills_global)
                    else -> group.title
                },
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = RaftTheme.colors.foregroundMuted
            )
            RaftText(
                text = "($count)",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.foregroundHint
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md)
        ) {
            group.paths.filter { it.skills.isNotEmpty() }.forEach { pathGroup ->
                MembersAgentSkillPathGroup(pathGroup)
            }
        }
    }
}

@Composable
private fun MembersAgentSkillPathGroup(pathGroup: AgentSkillPathGroup) {
    val colors = RaftTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        // `mb-2 flex min-w-0 items-center gap-2`: the InlineCode path (`rounded-sticker px-1 py-px
        // bg-fill-muted`, mono-meta ink-3) and its mono "(n)". Omitted when path is blank (e.g. Built-in skills).
        if (pathGroup.path.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = RaftAppSpacing.Sm),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RaftText(
                    text = pathGroup.path,
                    style = RaftTheme.typography.monoMeta,
                    color = colors.foregroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .background(colors.fillMuted, RoundedCornerShape(RaftRadius.Sticker))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
                RaftText(
                    text = "(${pathGroup.skills.size})",
                    style = RaftTheme.typography.monoMeta,
                    color = colors.foregroundHint
                )
            }
        }
        // raft-ui Card as a `ul` with `rule-y rule-line-hairline`: hairlines between the rows.
        Column(modifier = Modifier.fillMaxWidth().membersRaftCard()) {
            pathGroup.skills.forEachIndexed { index, skill ->
                if (index > 0) RaftSeparator()
                MembersAgentSkillRow(skill)
            }
        }
    }
}

/**
 * Web SkillRow: one line (chevron, name, `/command` tag, truncated description); a tap expands the
 * full description under it (`mt-1 pl-[22px]`).
 */
@Composable
private fun MembersAgentSkillRow(skill: AgentSkillSummary) {
    var open by remember(skill.name) { mutableStateOf(false) }
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val detail = skill.detail?.takeIf { it.isNotBlank() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .raftClickable(onClick = { open = !open }, tier = RaftHoverTier.Subtle)
            .semantics { if (open) collapse { open = false; true } else expand { open = true; true } }
            .padding(horizontal = 12.dp, vertical = RaftAppSpacing.Sm)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftLucideIcon(
                name = if (open) RaftLucideIconName.ChevronDown else RaftLucideIconName.ChevronRight,
                modifier = Modifier.size(14.dp),
                color = raftArgbHex(colors.foregroundHint)
            )
            RaftText(
                text = skill.name,
                style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 1
            )
            skill.command?.let { command ->
                RaftBadge(text = "/$command", appearance = RaftBadgeAppearance.Outline)
            }
            if (!open && detail != null) {
                RaftText(
                    text = detail,
                    style = typography.caption,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        if (open && detail != null) {
            RaftText(
                text = detail,
                style = typography.caption,
                color = colors.foregroundMuted,
                modifier = Modifier.padding(start = 22.dp, top = RaftAppSpacing.Xs)
            )
        }
    }
}

@Composable
internal fun MembersAgentChatTab(
    detail: AgentDetailSnapshot?,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    timeContext: RaftTimeContext,
    pageVisibleTick: Int,
    modifier: Modifier = Modifier,
    /** `agent_dm_policy_v0` is on for this server: show Can send / Can receive (and load them). */
    agentDmPolicyEnabled: Boolean = false,
    agentsApiClient: RaftAgentsApiClient? = null,
) {
    val inheritedTimeContextProvider = LocalRaftTimeContextProvider.current
    val baseFallbackTimeCapabilities = remember(timeContext) { timeContext.toRaftTimeCapabilities() }
    val runtimeTimeFormat = RaftTimeFormatRuntime.observe(fallback = baseFallbackTimeCapabilities.timeFormat)
    val runtimeTimeZone = RaftTimeZoneRuntime.observe()
    val fallbackTimeCapabilities =
        remember(baseFallbackTimeCapabilities, runtimeTimeFormat, runtimeTimeZone) {
            baseFallbackTimeCapabilities.withRuntimePreferences(
                timeFormat = runtimeTimeFormat,
                preferredTimeZoneId = runtimeTimeZone,
            )
        }
    val fallbackTimeContextProvider =
        rememberLiveRaftTimeContext(
            capabilities = fallbackTimeCapabilities,
            pageVisibleTick = pageVisibleTick,
            active = inheritedTimeContextProvider == null
        )
    val timeContextProvider = inheritedTimeContextProvider ?: fallbackTimeContextProvider
    CompositionLocalProvider(LocalRaftTimeContextProvider provides timeContextProvider) {
        MembersAgentChatTabContent(
            detail = detail,
            currentServerId = currentServerId,
            serverMembersState = serverMembersState,
            agentDmPolicyClient = agentsApiClient?.takeIf { agentDmPolicyEnabled },
            modifier = modifier
        )
    }
}

@Composable
private fun MembersAgentChatTabContent(
    detail: AgentDetailSnapshot?,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    agentDmPolicyClient: RaftAgentsApiClient?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
    ) {
        RaftSectionEyebrow(text = stringResource(Res.string.member_section_agent_channels_dms))
        RaftText(
            text = stringResource(Res.string.member_section_channels),
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foregroundMuted
        )
        val channels = detail?.channels.orEmpty().filter { it.archivedAt.isNullOrBlank() }
        if (channels.isEmpty()) {
            RaftText(
                text = stringResource(Res.string.member_state_no_active_channels),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundHint
            )
        } else {
            // raft-ui ListRow rows in an inset group (one card, hairlines between rows).
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                channels.forEachIndexed { index, channel ->
                    MembersAgentChannelRow(
                        channel = channel,
                        detail = detail,
                        currentServerId = currentServerId,
                        serverMembersState = serverMembersState,
                        divider = index > 0,
                    )
                }
            }
        }
        RaftSeparator()
        RaftText(
            text = stringResource(Res.string.member_section_private_chats),
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foregroundMuted
        )
        // Web AgentChatTab: the agent's DM settings head its DMs section, shown even with no
        // channels and no DMs. Null client = `agent_dm_policy_v0` off: nothing composed, no request.
        val dmPolicyAgentId = detail?.agentId
        if (agentDmPolicyClient != null && dmPolicyAgentId != null) {
            MembersAgentDmPolicySection(agentId = dmPolicyAgentId, agentsApiClient = agentDmPolicyClient)
        }
        RaftText(
            text = stringResource(Res.string.member_hint_chat_audit_only),
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.foregroundHint
        )
        RaftSeparator()
        val rows = detail?.directMessages.orEmpty()
        if (rows.isEmpty()) {
            RaftText(
                text = stringResource(Res.string.member_state_no_agent_dms),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundHint
            )
        } else {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                rows.take(8).forEachIndexed { index, row ->
                    MembersAgentDmRow(row, currentServerId, serverMembersState, divider = index > 0)
                }
            }
        }
    }
}

internal fun membersAgentChannelRowIcon(channel: AgentChannelSummary): RaftLucideIconName =
    if (channel.loungeAgent != null || !channel.loungeAgentId.isNullOrBlank() || isAgentLoungeSlug(channel.name)) {
        AgentLoungeIcon
    } else {
        channel.type.threadChannelHeaderIcon()
    }

/** Resolves the lounge owner's display name for [channel], or null if unknown or not a lounge. */
internal fun membersAgentChannelRowLoungeAgentName(
    channel: AgentChannelSummary,
    detail: AgentDetailSnapshot?,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    knownLoungesByServer: Map<String, Map<String, build.raft.app.data.RaftAgentLounge>> = RaftAgentLounges.lounges.value,
): String? {
    val serverLounge = channel.loungeAgent
    // Server reports `loungeAgent.id == null` when the agent row is gone -> bare "Lounge".
    if (serverLounge != null && serverLounge.id.isNullOrBlank()) return null
    val loungeAgentId =
        serverLounge?.id?.trim()?.takeIf(String::isNotEmpty)
            ?: channel.loungeAgentId?.trim()?.takeIf(String::isNotEmpty)
            ?: return null
    val memberProfile =
        currentServerId
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { serverMembersState.memberProfile(ServerId(it), loungeAgentId) }
    val fromMembers =
        loungeAgentDisplayName(memberProfile?.displayName)
            ?: loungeAgentDisplayName(memberProfile?.handle)
    if (fromMembers != null) return fromMembers
    val summary = detail?.summary?.takeIf { it.id.trim() == loungeAgentId }
    val fromSummary =
        loungeAgentDisplayName(summary?.displayName)
            ?: loungeAgentDisplayName(summary?.name)
    if (fromSummary != null) return fromSummary
    val fromLounges =
        currentServerId
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { sid ->
                knownLoungesByServer[sid]?.values?.firstOrNull { it.agentId == loungeAgentId }?.displayAgentName?.let(::loungeAgentDisplayName)
            }
            ?: knownLoungesByServer.values.firstNotNullOfOrNull { byChannel ->
                byChannel[channel.id]?.takeIf { it.agentId == loungeAgentId }?.displayAgentName?.let(::loungeAgentDisplayName)
            }
            ?: knownLoungesByServer.values.firstNotNullOfOrNull { byChannel ->
                byChannel.values.firstOrNull { it.agentId == loungeAgentId }?.displayAgentName?.let(::loungeAgentDisplayName)
            }
    if (fromLounges != null) return fromLounges
    return serverLounge?.preferredName?.let(::loungeAgentDisplayName)
}

/**
 * Display title for one channel row on an agent's profile (#triage:#789): Lounges show
 * "{Name}'s Lounge" (or bare "Lounge" while the agent is unknown), never the internal `_lounge-...` slug.
 */
internal fun membersAgentChannelRowTitleNow(
    channel: AgentChannelSummary,
    detail: AgentDetailSnapshot?,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
): String {
    if (channel.loungeAgent == null && channel.loungeAgentId.isNullOrBlank() && !isAgentLoungeSlug(channel.name)) {
        return channel.name
    }
    val agentName = membersAgentChannelRowLoungeAgentName(channel, detail, currentServerId, serverMembersState)
    return formatLoungeTitle(agentName)
}

@Composable
private fun MembersAgentChannelRow(
    channel: AgentChannelSummary,
    detail: AgentDetailSnapshot?,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    divider: Boolean = false,
) {
    // raft-ui ListRow (plain): the channel's 20dp icon (sofa for an agent's Lounge, slock #16325),
    // its name, its description (up to 2 lines); a muted channel ends with the bell-off icon and a soft Muted tag.
    val isLounge = channel.loungeAgent != null || !channel.loungeAgentId.isNullOrBlank() || isAgentLoungeSlug(channel.name)
    val knownLoungesByServer by RaftAgentLounges.lounges.collectAsState()
    val title =
        if (isLounge) {
            agentLoungeTitle(
                membersAgentChannelRowLoungeAgentName(
                    channel = channel,
                    detail = detail,
                    currentServerId = currentServerId,
                    serverMembersState = serverMembersState,
                    knownLoungesByServer = knownLoungesByServer,
                ),
            )
        } else {
            channel.name
        }
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        divider = divider,
        description = channel.description?.takeIf { it.isNotBlank() },
        wrapDescription = true,
        descriptionMaxLines = 2,
        leading = { RaftContentLucideIcon(membersAgentChannelRowIcon(channel), size = 20.dp) },
        trailing = if (channel.activityMuted) {
            {
                RaftContentLucideIcon(RaftLucideIconName.BellOff)
                RaftBadge(
                    text = stringResource(Res.string.member_label_muted),
                    appearance = RaftBadgeAppearance.Soft,
                    variant = RaftBadgeVariant.Muted
                )
            }
        } else {
            null
        }
    )
}

internal fun SharedServerMembersState.membersAgentDmPeerProfile(
    row: AgentDmSummary,
    currentServerId: String?
): MemberProfile? {
    val cleanServerId = currentServerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val cleanPeerId = row.peerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val profile = memberProfile(ServerId(cleanServerId), cleanPeerId) ?: return null
    return profile.takeIf {
        it.id.value.trim() == cleanPeerId &&
            it.serverId?.value?.trim() == cleanServerId
    }
}

@Composable
private fun MembersAgentDmRow(
    row: AgentDmSummary,
    currentServerId: String?,
    serverMembersState: SharedServerMembersState,
    divider: Boolean = false
) {
    val avatarCacheIdentity =
        remember(row.peerId, currentServerId, serverMembersState) {
            serverMembersState
                .membersAgentDmPeerProfile(row, currentServerId)
                ?.raftAvatarCacheIdentity(currentServerId)
        }
    // raft-ui AvatarListRow: the 35dp peer avatar, name, "Agent DM · @handle" in Space Mono,
    // the last message as the preview (up to 3 lines) with an Activity only tag, the time on
    // the right.
    RaftListRow(
        title = row.peerName,
        divider = divider,
        subtitle = "${stringResource(Res.string.member_label_agent_dm)} · @${row.peerName}",
        description = row.lastMessagePreview?.let(::markdownToPreviewText)?.takeIf { it.isNotBlank() },
        wrapDescription = true,
        descriptionMaxLines = 3,
        alignTop = true,
        leading = {
            // web AgentDMConversationCard: the peer is an agent (`kind: "agent"`), its face or the robot.
            RaftAppAvatarSticker(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = row.peerAvatarUrl,
                label = row.peerName,
                size = RaftAvatarSize.Md,
                cacheSubject = avatarCacheIdentity?.subject,
                cacheServerId = avatarCacheIdentity?.serverId,
            )
        },
        badge = {
            RaftBadge(
                text = stringResource(Res.string.member_label_activity_only),
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Muted
            )
        },
        trailing = {
            RaftRelativeTimestampText(
                value = row.lastMessageAt,
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.foregroundHint,
                maxLines = 1
            )
        }
    )
}

@Composable
internal fun MembersAgentRemindersTab(
    detail: AgentDetailSnapshot?,
    timeContext: RaftTimeContext,
    onOpenMessageRef: (String) -> Unit,
    modifier: Modifier = Modifier,
    runsInputs: MembersAgentRemindersRunsInputs? = null,
) {
    val rows = detail?.reminders.orEmpty()
    val emptyState: @Composable () -> Unit = {
        RaftEmptyState(
            title = stringResource(Res.string.member_state_no_reminders),
            description = stringResource(Res.string.member_hint_no_scheduled_reminders),
            icon = { RaftContentLucideIcon(RaftLucideIconName.AlarmClock, size = RaftEmptyStateDefaults.IconSize) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 220.dp, max = 520.dp)
                .fillMaxSize()
        )
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (runsInputs != null && runsInputs.enabled) {
            val snapshot = detail?.remindersSnapshot
            val isLoading =
                snapshot == null ||
                    snapshot.loadState == AgentRemindersLoadState.Loading ||
                    (!snapshot.includesFired && snapshot.loadState != AgentRemindersLoadState.Error)
            when {
                snapshot?.loadState == AgentRemindersLoadState.Error -> {
                    val error = snapshot.error
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RaftBanner(
                            description =
                                error?.serverMessage?.takeIf { it.isNotBlank() }
                                    ?: stringResource(Res.string.agent_reminders_load_failed),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            action =
                                runsInputs.onRetryList?.let { retry ->
                                    {
                                        RaftButton(
                                            text = stringResource(Res.string.common_retry),
                                            onClick = retry,
                                            variant = RaftButtonVariant.Default,
                                            size = RaftButtonSize.Md,
                                        )
                                    }
                                },
                            modifier = Modifier.fillMaxWidth().testTag("agent-reminders-error"),
                        )
                        RaftTraceIdNote(traceId = error?.traceId)
                    }
                }
                isLoading -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("agent-reminders-loading"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        repeat(3) {
                            RaftSkeleton(Modifier.fillMaxWidth().height(52.dp))
                        }
                    }
                }
                else -> {
                    ReminderRunsList(
                        reminders = rows,
                        managedBy = snapshot?.managedBy,
                        reminderAppInstalled = snapshot?.reminderAppInstalled == true,
                        agentName = runsInputs.agentName,
                        timeContext = timeContext,
                        nowEpochMillis = runsInputs.nowEpochMillis,
                        empty = emptyState,
                        onOpenReminder = runsInputs.onOpenReminder,
                        onOpenMessageRef = onOpenMessageRef,
                    )
                }
            }
        } else if (rows.isEmpty()) {
            emptyState()
        } else {
            rows.take(8).forEach { reminder ->
                MembersAgentReminderCard(reminder, timeContext, onOpenMessageRef)
            }
        }
    }
}

@Composable
internal fun MembersAgentReminderCard(
    reminder: AgentReminderSummary,
    timeContext: RaftTimeContext,
    onOpenMessageRef: (String) -> Unit
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    // web AgentRemindersSection `ReminderCard`: a non-interactive raft-ui SurfaceListItem with the
    // title (`text-subhead font-semibold`), then `mt-1` when it fires (`text-caption` in ink,
    // relative, then the date in Space Mono), then its recurrence and the message it points at.
    RaftCard(modifier = Modifier.fillMaxWidth(), variant = RaftCardVariant.Inset) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            RaftText(
                text = reminder.title,
                style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RaftLucideIcon(
                        RaftLucideIconName.Clock,
                        modifier = Modifier.size(14.dp),
                        color = raftArgbHex(colors.foregroundMuted)
                    )
                    RaftText(
                        text = reminder.fireAt.membersReminderRelativeTime(timeContext),
                        style = typography.caption,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                RaftText(
                    text = reminder.fireAt.membersReminderShortDateTime(timeContext),
                    style = typography.monoMeta,
                    color = colors.foregroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            val recurrence = reminder.recurrenceDescription?.takeIf { it.isNotBlank() }
            val messageRef = reminder.messageRef?.takeIf { it.isNotBlank() }
            if (recurrence != null || messageRef != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (recurrence != null) {
                        // web: `<Badge appearance="outline">` with Lucide `Repeat`.
                        RaftBadge(
                            text = recurrence,
                            appearance = RaftBadgeAppearance.Outline,
                            modifier = Modifier.weight(1f, fill = false),
                            icon = { RaftContentLucideIcon(RaftLucideIconName.Repeat, size = 14.dp) }
                        )
                    }
                    if (messageRef != null) {
                        val permalink = reminder.messagePermalink?.takeIf { it.isNotBlank() }
                        // The badge sits in a 44dp-tall target when it opens the message.
                        Box(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .then(if (permalink != null) Modifier.heightIn(min = 44.dp) else Modifier),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            // web AgentRemindersSection (slock #19212): a soft Badge in machine type, the
                            // `information` button that opens the message, or `muted` when there is none.
                            RaftReferenceBadge(
                                text = messageRef,
                                icon = { RaftContentLucideIcon(RaftLucideIconName.Link, size = 14.dp) },
                                onClick = permalink?.let { link -> { onOpenMessageRef(link) } }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Web `AgentWorkspace` on a phone: the workspace path bar (copy), the tree header (Workspace +
 * refresh) and the tree, each bar full width over a `line-seam` rule, the rows in Space Mono.
 * The web's hidden-files toggle is not here: the app does not list hidden files.
 */
@Composable
internal fun MembersAgentWorkspaceTab(
    treeState: MembersAgentWorkspaceTreeState,
    expandedDirs: Set<String>,
    loadedDirs: Map<String, List<RaftWorkspaceNode>>,
    loadingDirs: Set<String>,
    dirErrors: Map<String, String>,
    /** The path bar's text; null hides the bar (an external agent has no local path to copy). */
    workspacePath: String?,
    onCopyPath: (String) -> Unit,
    onRefresh: () -> Unit,
    onToggleDirectory: (String) -> Unit,
    onRetryDirectory: (String) -> Unit,
    onSelectFile: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val errorStrings = localizedErrorPresentationStrings()
    val colors = RaftTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        if (workspacePath != null) {
            MembersWorkspaceBar {
                RaftText(
                    text = workspacePath,
                    style = RaftTheme.typography.monoMeta,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Web CopyIconButton: a check in foreground ink for 1.5s once copied.
                var copied by remember(workspacePath) { mutableStateOf(false) }
                LaunchedEffect(copied) {
                    if (copied) {
                        delay(1_500)
                        copied = false
                    }
                }
                RaftIconButton(
                    onClick = {
                        onCopyPath(workspacePath)
                        copied = true
                    },
                    tooltip =
                        stringResource(
                            if (copied) Res.string.member_action_copied_workspace_path else Res.string.member_action_copy_workspace_path
                        ),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md
                ) {
                    RaftLucideIcon(
                        if (copied) RaftLucideIconName.Check else RaftLucideIconName.Copy,
                        Modifier.size(18.dp),
                        color = raftArgbHex(if (copied) colors.foreground else colors.foregroundHint)
                    )
                }
            }
        }
        MembersWorkspaceBar(horizontalArrangement = Arrangement.SpaceBetween) {
            RaftSectionEyebrow(text = stringResource(Res.string.member_section_workspace))
            // icon-md, pulled out by its icon inset so the glyph ends on the 12dp line (web headEdges).
            RaftIconButton(
                onClick = onRefresh,
                tooltip = stringResource(Res.string.member_action_refresh),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Md,
                modifier = Modifier.offset(x = 7.dp)
            ) {
                RaftLucideIcon(RaftLucideIconName.RefreshCw, Modifier.size(18.dp), color = raftArgbHex(colors.foregroundMuted))
            }
        }
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            when (treeState) {
                MembersAgentWorkspaceTreeState.Idle,
                MembersAgentWorkspaceTreeState.Loading ->
                    MembersWorkspaceCenteredHint(stringResource(Res.string.member_state_workspace_loading))
                MembersAgentWorkspaceTreeState.Empty ->
                    MembersWorkspaceEmptyState(stringResource(Res.string.member_state_no_files), onRefresh)
                // Web AgentWorkspace (botiverse/slock #13604): a revoked Computer never comes back, so
                // the panel says to move the agent, with no Retry.
                is MembersAgentWorkspaceTreeState.Error ->
                    if (treeState.error.code == ComputerAccessRevokedErrorCode) {
                        MembersWorkspaceErrorState(
                            AgentBlockedState.ComputerAccessRevoked.localizedStatusLabel(),
                            onRefresh = null
                        )
                    } else {
                        MembersWorkspaceErrorState(stringResource(Res.string.member_error_workspace_load), onRefresh)
                    }
                is MembersAgentWorkspaceTreeState.NoPermission ->
                    MembersWorkspaceErrorState(
                        stringResource(
                            Res.string.member_error_workspace_hidden,
                            treeState.blocker.userFacingMessage(errorStrings)
                        ),
                        onRefresh
                    )
                is MembersAgentWorkspaceTreeState.Content ->
                    MembersWorkspaceTreeView(
                        root = treeState.snapshot.root,
                        expandedDirs = expandedDirs,
                        loadedDirs = loadedDirs,
                        loadingDirs = loadingDirs,
                        dirErrors = dirErrors,
                        onToggleDirectory = onToggleDirectory,
                        onRetryDirectory = onRetryDirectory,
                        onSelectFile = onSelectFile
                    )
            }
        }
    }
}

/**
 * Web AgentWorkspace's path bar: the path the runtime reported, else `~/.slock/agents/<id>/`;
 * none for an external agent (web `hosted`), which has no local path to copy.
 */
internal fun membersAgentWorkspacePath(agentId: String, summary: AgentDetailSummary?): String? {
    if (summary?.isExternal == true) return null
    return summary?.workspacePath?.trim()?.takeIf { it.isNotEmpty() } ?: "~/.slock/agents/$agentId/"
}

/** Web workspace bars: `px-3 py-1.5`, a `line-seam` rule below, full width. */
@Composable
private fun MembersWorkspaceBar(
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    content: @Composable RowScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = horizontalArrangement,
            content = content
        )
        Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
    }
}

/** Web `px-3 py-4 text-center text-callout text-foreground-hint`. */
@Composable
private fun MembersWorkspaceCenteredHint(text: String) {
    RaftText(
        text = text,
        style = RaftTheme.typography.callout,
        color = RaftTheme.colors.foregroundHint,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp)
    )
}

@Composable
private fun MembersWorkspaceTreeView(
    root: RaftWorkspaceNode,
    expandedDirs: Set<String>,
    loadedDirs: Map<String, List<RaftWorkspaceNode>>,
    loadingDirs: Set<String>,
    dirErrors: Map<String, String>,
    onToggleDirectory: (String) -> Unit,
    onRetryDirectory: (String) -> Unit,
    onSelectFile: (String) -> Unit
) {
    val rows = remember(root, expandedDirs, loadedDirs) {
        membersWorkspaceRows(root.children, expandedDirs, loadedDirs)
    }
    if (rows.isEmpty()) {
        MembersWorkspaceCenteredHint(stringResource(Res.string.member_state_no_files))
        return
    }
    // The tab's list scrolls; the rows are plain children of its item.
    Column(modifier = Modifier.fillMaxWidth()) {
        rows.forEach { row ->
            key("workspace-${row.node.path}") {
                MembersWorkspaceNodeRow(
                    row = row,
                    expanded = row.node.path in expandedDirs,
                    loaded = row.node.path in loadedDirs || row.node.children.isNotEmpty(),
                    loading = row.node.path in loadingDirs,
                    errorMessage = dirErrors[row.node.path],
                    onToggleDirectory = onToggleDirectory,
                    onRetryDirectory = onRetryDirectory,
                    onSelectFile = onSelectFile
                )
            }
        }
    }
}

internal object MembersWorkspaceTestTags {
    const val DirLoadErrorPrefix = "workspace-dir-load-error-"
    const val DirLoadErrorRetryPrefix = "workspace-dir-load-error-retry-"
}

@Composable
private fun MembersWorkspaceNodeRow(
    row: MembersWorkspaceFlatNode,
    expanded: Boolean,
    loaded: Boolean,
    loading: Boolean,
    errorMessage: String?,
    onToggleDirectory: (String) -> Unit,
    onRetryDirectory: (String) -> Unit,
    onSelectFile: (String) -> Unit
) {
    val node = row.node
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val muted = raftArgbHex(colors.foregroundMuted)
    val folder = node.kind == RaftWorkspaceFileKind.Folder
    // Web TreeNode: `py-1 pr-2 gap-1`, Space Mono code text; a folder starts 8dp + 16dp per level
    // (chevron, then the folder), a file 22dp + 16dp per level so its icon lines up with the
    // folder's. 14dp glyphs; no sizes.
    val expandedStateLabel = if (folder) stringResource(Res.string.common_state_expanded) else null
    val collapsedStateLabel = if (folder) stringResource(Res.string.common_state_collapsed) else null
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .raftClickable(
                    onClick = { if (folder) onToggleDirectory(node.path) else onSelectFile(node.path) },
                    role = Role.Button,
                    tier = RaftHoverTier.Subtle,
                )
                .then(
                    if (folder) {
                        Modifier.semantics {
                            stateDescription = if (expanded) expandedStateLabel.orEmpty() else collapsedStateLabel.orEmpty()
                        }
                    } else {
                        Modifier
                    }
                )
                .padding(start = (row.depth * 16 + if (folder) 8 else 22).dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (folder) {
                if (loading) {
                    // #70 (@artin 06-23): the spinner stands in for the chevron while the
                    // directory loads.
                    RaftIconSpinner(size = 14.dp, color = RaftColor.TextBlack)
                } else {
                    RaftLucideIcon(
                        if (expanded) RaftLucideIconName.ChevronDown else RaftLucideIconName.ChevronRight,
                        Modifier.size(14.dp),
                        color = raftArgbHex(colors.foregroundHint)
                    )
                }
            }
            RaftLucideIcon(node.membersWorkspaceIconName(expanded), Modifier.size(14.dp), color = muted)
            RaftText(
                text = node.name.ifBlank { node.path },
                style = typography.monoCode.copy(
                    fontWeight =
                        when {
                            folder -> FontWeight.Medium
                            node.name == "memory.md" -> FontWeight.Bold
                            else -> FontWeight.Normal
                        }
                ),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (loading) {
                RaftText(
                    text = stringResource(Res.string.common_loading),
                    style = typography.caption,
                    color = colors.foregroundHint,
                    maxLines = 1
                )
            }
        }
        // Web WorkspaceDirLoadError (slock #19718, #19728): shown only while the folder stays
        // expanded, is neither loading nor loaded, and carries a load error.
        if (folder && expanded && !loading && !loaded && errorMessage != null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("${MembersWorkspaceTestTags.DirLoadErrorPrefix}${node.path}")
                        .padding(start = ((row.depth + 1) * 16 + 22).dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RaftLucideIcon(
                    RaftLucideIconName.TriangleAlert,
                    Modifier.size(12.dp),
                    color = raftArgbHex(colors.warningStrong),
                )
                RaftText(
                    text = stringResource(Res.string.member_error_workspace_child_load),
                    style = typography.caption,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                RaftButton(
                    text = stringResource(Res.string.common_retry),
                    onClick = { onRetryDirectory(node.path) },
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Compact,
                    modifier = Modifier.testTag("${MembersWorkspaceTestTags.DirLoadErrorRetryPrefix}${node.path}"),
                )
            }
        }
    }
}

@Composable
private fun MembersWorkspaceEmptyState(message: String, onRefresh: () -> Unit) {
    RaftEmptyState(
        title = message,
        modifier = Modifier.fillMaxWidth(),
        icon = { RaftContentLucideIcon(RaftLucideIconName.FolderOpen, size = RaftEmptyStateDefaults.IconSize) },
        actions = {
            RaftButton(
                text = stringResource(Res.string.common_retry),
                onClick = onRefresh,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                leadingIcon = { build.raft.app.components.RaftSlotIcon(RaftLucideIconName.RefreshCw) },
            )
        },
    )
}

@Composable
private fun MembersWorkspaceErrorState(message: String, onRefresh: (() -> Unit)?) {
    RaftEmptyState(
        title = message,
        modifier = Modifier.fillMaxWidth(),
        icon = { RaftContentLucideIcon(RaftLucideIconName.TriangleAlert, size = RaftEmptyStateDefaults.IconSize) },
        // No Retry for an error a retry cannot fix (web `isFinalLoadError`).
        actions =
            onRefresh?.let { refresh ->
                {
                    RaftButton(
                        text = stringResource(Res.string.common_retry),
                        onClick = refresh,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        leadingIcon = { build.raft.app.components.RaftSlotIcon(RaftLucideIconName.RefreshCw) },
                    )
                }
            },
    )
}

@Composable
internal fun MembersAgentAppsTab(
    agentId: MemberId,
    detail: AgentDetailSnapshot?,
    timeContext: RaftTimeContext,
    onOpenUrl: (String) -> Unit,
    appEventsLoader: MembersAgentAppEventsLoader?,
    appEventLoader: MembersAgentAppEventLoader?,
    modifier: Modifier = Modifier,
    /** Revoke access and per-grant Revoke (web AgentAppAccessTab); null offers neither. */
    appAccess: MembersAgentAppAccessBinding? = null,
    appEventsState: MembersAgentAppEventsState = remember(agentId) { MembersAgentAppEventsState() },
    fetchEnabled: Boolean = true,
) {
    // Web AgentAppAccessTab (`stack-y-6`): pending requests (when any), the Apps section (Grant
    // Access form, MCP Apps + ordinary App grants), then App events (hidden until at least one
    // event exists or loading fails, botiverse/slock#17263).
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        MembersAgentAppsSection(
            agentId = agentId,
            detail = detail,
            timeContext = timeContext,
            onOpenUrl = onOpenUrl,
            appAccess = appAccess,
            fetchEnabled = fetchEnabled,
        )
        MembersAgentAppEventsSection(
            agentId = agentId,
            loader = appEventsLoader,
            detailLoader = appEventLoader,
            timeContext = timeContext,
            state = appEventsState,
            fetchEnabled = fetchEnabled,
        )
    }
}

internal const val MembersAgentAppsTitleTag: String = "agent-apps-title"

private sealed interface McpModelAgentAppsLoadState {
    data object Off : McpModelAgentAppsLoadState
    data object Loading : McpModelAgentAppsLoadState
    data class Ready(val apps: List<McpModelAgentApp>) : McpModelAgentAppsLoadState
    data class Error(val traceId: String?) : McpModelAgentAppsLoadState
}

@Composable
private fun MembersAgentAppsSection(
    agentId: MemberId,
    detail: AgentDetailSnapshot?,
    timeContext: RaftTimeContext,
    onOpenUrl: (String) -> Unit,
    appAccess: MembersAgentAppAccessBinding?,
    fetchEnabled: Boolean = true,
) {
    val errorStrings = localizedErrorPresentationStrings()
    val scope = rememberCoroutineScope()
    // Web AgentDetailPanel `canManageAgentAccess`: every Revoke, pending approval, and confirmation needs it.
    val canManage = appAccess?.canManage?.invoke(detail) == true
    val mcpHost = appAccess?.mcpApps
    val fallbackRevokeState = remember { MutableStateFlow(AgentAppGrantsRevokeState()) }
    val revokeState by (appAccess?.store?.state ?: fallbackRevokeState).collectAsState()
    val appLogins = detail?.appLogins
    val items = appLogins?.items.orEmpty()
    val pending = remember(items) { membersAgentAppPendingRequests(items) }

    // Shared/personal account model (`mcp_account_model`, `slock#18150` / `#18162`): reads
    // `GET /api/mcp/agents/:agentId/apps`; on 404 `managed_mcp_account_model_off` falls back cleanly
    // to the legacy MCP rows below.
    val modelFlagOn = mcpHost?.mcpAccountModelEnabled == true
    var mcpModelState by remember(agentId, mcpHost, modelFlagOn) {
        mutableStateOf<McpModelAgentAppsLoadState>(
            if (modelFlagOn) McpModelAgentAppsLoadState.Loading else McpModelAgentAppsLoadState.Off
        )
    }
    var mcpModelReloadNonce by remember(agentId, mcpHost) { mutableStateOf(0) }
    val currentShownAgentId = rememberUpdatedState(agentId)

    suspend fun reloadMcpModelApps() {
        val activeHost = mcpHost ?: return
        val capturedAgentId = agentId
        when (val res = activeHost.loadAgentMcpModelApps(capturedAgentId)) {
            is DataResult.Content -> {
                if (currentShownAgentId.value != capturedAgentId) return
                mcpModelState = McpModelAgentAppsLoadState.Ready(res.data)
            }
            is DataResult.Error -> {
                if (currentShownAgentId.value != capturedAgentId) return
                if (res.error.isMcpAccountModelOff()) {
                    mcpModelState = McpModelAgentAppsLoadState.Off
                } else if (mcpModelState !is McpModelAgentAppsLoadState.Ready) {
                    // Failed re-read keeps what is already on screen (web `useMcpModelRead`).
                    mcpModelState = McpModelAgentAppsLoadState.Error(res.error.traceId)
                }
            }
            is DataResult.NoPermission -> {
                if (currentShownAgentId.value != capturedAgentId) return
                if (mcpModelState !is McpModelAgentAppsLoadState.Ready) {
                    mcpModelState = McpModelAgentAppsLoadState.Error(res.blocker.traceId)
                }
            }
            is DataResult.Empty -> {
                if (currentShownAgentId.value != capturedAgentId) return
                mcpModelState = McpModelAgentAppsLoadState.Ready(emptyList())
            }
        }
    }

    LaunchedEffect(agentId, mcpHost, modelFlagOn, mcpModelReloadNonce, fetchEnabled) {
        if (!fetchEnabled || !modelFlagOn || mcpHost == null) return@LaunchedEffect
        reloadMcpModelApps()
    }

    val mcpModelActive = modelFlagOn && mcpModelState != McpModelAgentAppsLoadState.Off

    // Managed MCP Apps for this Agent (`GET /api/mcp/agents/:agentId`, legacy path when `mcp_account_model` is OFF).
    // Keyed by `agentId` so switching Agents drops old rows, errors, and open dialogs immediately.
    var mcpApps by remember(agentId, mcpHost) { mutableStateOf<List<McpAgentAppView>>(emptyList()) }
    var mcpError by remember(agentId, mcpHost) { mutableStateOf<Pair<String, String?>?>(null) }
    var changingMcpApp by remember(agentId, mcpHost) { mutableStateOf<McpAgentAppView?>(null) }
    var revokingMcpApp by remember(agentId, mcpHost) { mutableStateOf<McpAgentAppView?>(null) }
    var revokingMcpInFlight by remember(agentId, mcpHost) { mutableStateOf(false) }
    var revokingMcpError by remember(agentId, mcpHost) { mutableStateOf<Pair<String, String?>?>(null) }
    var mcpReloadNonce by remember(agentId, mcpHost) { mutableStateOf(0) }
    val mcpLoadFailedText = stringResource(Res.string.member_mcp_load_failed)
    val mcpRevokeFailedText = stringResource(Res.string.member_mcp_revoke_failed)

    LaunchedEffect(agentId, mcpHost, mcpReloadNonce, mcpModelActive, fetchEnabled) {
        if (!fetchEnabled || mcpModelActive) return@LaunchedEffect
        val activeHost = mcpHost ?: return@LaunchedEffect
        when (val res = activeHost.loadAgentMcpApps(agentId)) {
            is DataResult.Content -> {
                mcpApps = res.data
                mcpError = null
            }
            is DataResult.Error -> {
                mcpError = (res.error.serverMessage ?: mcpLoadFailedText) to res.error.traceId
            }
            is DataResult.NoPermission -> {
                mcpError = (res.blocker.serverMessage ?: mcpLoadFailedText) to res.blocker.traceId
            }
            is DataResult.Empty -> {
                mcpApps = emptyList()
                mcpError = null
            }
        }
    }

    val activeMcpApps = remember(mcpApps) { mcpApps.filter { it.isGrantedToAgent() } }
    val grantableMcpApps = remember(mcpApps, mcpModelActive) { if (mcpModelActive) emptyList() else mcpApps.filter { !it.isGrantedToAgent() } }
    var granting by remember(agentId) { mutableStateOf(false) }
    val canOfferGrant =
        canManage &&
            appLogins?.loadState != AgentAppLoginLoadState.NoPermission &&
            appLogins?.loadState != AgentAppLoginLoadState.Error &&
            (appAccess?.onLoadGrantableApps != null || (!mcpModelActive && mcpHost != null))
    val agentDisplayName =
        detail?.summary?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: detail?.summary?.name?.trim()?.takeIf { it.isNotEmpty() }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (pending.isNotEmpty() && appLogins?.loadState != AgentAppLoginLoadState.NoPermission && appLogins?.loadState != AgentAppLoginLoadState.Error) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RaftText(
                    text = stringResource(Res.string.member_app_pending_title),
                    style = RaftTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = RaftTheme.colors.foreground
                )
                RaftListRowGroup(Modifier.fillMaxWidth()) {
                    val approveRequest = appAccess?.onApproveRequest
                    val denyRequest = appAccess?.onDenyRequest
                    pending.forEachIndexed { index, request ->
                        if (index > 0) RaftSeparator(Modifier.padding(start = 16.dp))
                        key(request.id) {
                            val approveHandler: (suspend () -> DataResult<Unit>)? =
                                if (approveRequest != null) {
                                    { approveRequest(agentId, request.id) }
                                } else {
                                    null
                                }
                            val denyHandler: (suspend () -> DataResult<Unit>)? =
                                if (denyRequest != null) {
                                    { denyRequest(agentId, request.id) }
                                } else {
                                    null
                                }
                            MembersAgentAppPendingRequestRow(
                                request = request,
                                canManage = canManage,
                                timeContext = timeContext,
                                onApprove = approveHandler,
                                onDeny = denyHandler,
                            )
                        }
                    }
                }
            }
        }
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RaftSectionEyebrow(
                        text =
                            if (agentDisplayName != null) {
                                stringResource(Res.string.member_app_list_title, agentDisplayName)
                            } else {
                                stringResource(Res.string.member_section_connected_apps)
                            },
                        modifier = Modifier.weight(1f).testTag(MembersAgentAppsTitleTag),
                    )
                    if (canOfferGrant && !granting) {
                        RaftButton(
                            text = stringResource(Res.string.member_app_grant_access),
                            onClick = { granting = true },
                            modifier = Modifier.testTag(MembersAgentGrantAccessButtonTag),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    }
                }
            }
            when (appLogins?.loadState) {
                AgentAppLoginLoadState.NoPermission ->
                    MembersDetailField(
                        stringResource(Res.string.member_tab_apps),
                        appLogins.permissionBlocker?.userFacingMessage(errorStrings)
                            ?: appLogins.errorCode?.userFacingErrorCodeMessage(errorStrings)
                            ?: stringResource(Res.string.member_error_apps_private)
                    )
                AgentAppLoginLoadState.Error ->
                    MembersDetailField(
                        stringResource(Res.string.member_tab_apps),
                        stringResource(Res.string.member_error_apps_load)
                    )
                else -> {
                    if (granting && canOfferGrant) {
                        MembersAgentGrantAccessForm(
                            agentId = agentId,
                            grantableMcpApps = grantableMcpApps,
                            onLoadGrantableApps = appAccess?.onLoadGrantableApps,
                            onGrantAppAccess = appAccess?.onGrantAppAccess,
                            mcpHost = mcpHost,
                            onCancel = { granting = false },
                            onDone = {
                                granting = false
                                mcpReloadNonce += 1
                            },
                        )
                    }
                    // The re-read after a revoke failed: the list stays as it is, and says so (web: the
                    // tab's warning banner with the server's reason), with the request's trace ID.
                    appLogins?.refreshError?.let { error ->
                        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            RaftBanner(
                                description = stringResource(Res.string.member_error_apps_load),
                                status = RaftBannerStatus.Warning,
                                size = RaftBannerSize.Sm
                            )
                            RaftTraceIdNote(error.traceId)
                        }
                    }
                    if (!mcpModelActive) {
                        mcpError?.let { (message, traceId) ->
                            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                RaftBanner(
                                    description = message,
                                    status = RaftBannerStatus.Warning,
                                    size = RaftBannerSize.Sm
                                )
                                RaftTraceIdNote(traceId)
                            }
                        }
                    }
                    // One flat row per App (MCP Apps + ordinary Apps by `clientId`) inside a single
                    // RaftListRowGroup (web AgentAppAccessTab / App detail v6).
                    val apps = remember(items) { membersAgentAppGrantGroups(items) }
                    val showEmptyApps =
                        if (mcpModelActive) {
                            apps.isEmpty() &&
                                mcpModelState is McpModelAgentAppsLoadState.Ready &&
                                (mcpModelState as McpModelAgentAppsLoadState.Ready).apps.isEmpty()
                        } else {
                            apps.isEmpty() && activeMcpApps.isEmpty()
                        }
                    val showGroup =
                        if (mcpModelActive) {
                            apps.isNotEmpty() ||
                                mcpModelState is McpModelAgentAppsLoadState.Error ||
                                (mcpModelState is McpModelAgentAppsLoadState.Ready &&
                                    (mcpModelState as McpModelAgentAppsLoadState.Ready).apps.isNotEmpty())
                        } else {
                            !showEmptyApps
                        }
                    if (showEmptyApps) {
                        RaftText(
                            text = stringResource(Res.string.member_state_no_connected_apps),
                            style = RaftTheme.typography.callout,
                            color = RaftTheme.colors.foregroundHint
                        )
                    } else if (showGroup) {
                        RaftListRowGroup(Modifier.fillMaxWidth()) {
                            var renderedCount = 0
                            if (mcpModelActive && mcpHost != null) {
                                when (val modelState = mcpModelState) {
                                    is McpModelAgentAppsLoadState.Error -> {
                                        renderedCount += 1
                                        MembersAgentMcpModelLoadFailedRow(
                                            traceId = modelState.traceId,
                                            onRetry = { mcpModelReloadNonce += 1 },
                                        )
                                    }
                                    is McpModelAgentAppsLoadState.Ready -> {
                                        modelState.apps.forEach { modelApp ->
                                            if (renderedCount > 0) RaftSeparator(Modifier.padding(start = 16.dp))
                                            renderedCount += 1
                                            key("mcp-model:${modelApp.appId}") {
                                                MembersAgentMcpModelAppRow(
                                                    app = modelApp,
                                                    agentId = agentId,
                                                    agentName = agentDisplayName.orEmpty(),
                                                    viewerUserId = mcpHost.viewerUserId,
                                                    host = mcpHost,
                                                    onReload = ::reloadMcpModelApps,
                                                )
                                            }
                                        }
                                    }
                                    McpModelAgentAppsLoadState.Loading,
                                    McpModelAgentAppsLoadState.Off,
                                    -> Unit
                                }
                            } else {
                                activeMcpApps.forEach { mcpApp ->
                                    if (renderedCount > 0) RaftSeparator(Modifier.padding(start = 16.dp))
                                    renderedCount += 1
                                    key("mcp:${mcpApp.id}") {
                                        MembersAgentMcpAppRow(
                                            app = mcpApp,
                                            agentName = agentDisplayName.orEmpty(),
                                            viewerUserId = mcpHost?.viewerUserId,
                                            canManage = canManage,
                                            onOpenUrl = onOpenUrl,
                                            onChange = { target -> changingMcpApp = target },
                                            revoking = revokingMcpInFlight && revokingMcpApp?.id == mcpApp.id,
                                            onRevoke = { target ->
                                                if (revokingMcpInFlight) return@MembersAgentMcpAppRow
                                                revokingMcpApp = target
                                                revokingMcpError = null
                                            }
                                        )
                                    }
                                }
                            }
                            apps.forEach { app ->
                                if (renderedCount > 0) RaftSeparator(Modifier.padding(start = 16.dp))
                                renderedCount += 1
                                key(app.clientId) {
                                    MembersAgentAppGrantsCard(
                                        group = app,
                                        canManage = canManage,
                                        timeContext = timeContext,
                                        onOpenUrl = onOpenUrl,
                                        onRevoke = { whole, grantIds ->
                                            appAccess?.store?.dispatch(
                                                AgentAppGrantsRevokeIntent.Start(
                                                    agentId = agentId,
                                                    clientId = app.clientId,
                                                    appName = app.name,
                                                    whole = whole,
                                                    grantIds = grantIds
                                                )
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // Web `revokingMcp && canManageAgentAccess`: MCP App Revoke asks first (v33 D2 `agent-revoke`),
    // keeping any failure inside the dialog so the viewer can retry or cancel.
    val pendingRevokeMcp = revokingMcpApp?.takeIf { canManage && !mcpModelActive }
    if (pendingRevokeMcp != null && mcpHost != null) {
        MembersAgentMcpRevokeDialog(
            app = pendingRevokeMcp,
            agentDisplayName = agentDisplayName,
            inFlight = revokingMcpInFlight,
            error = revokingMcpError,
            onDismiss = {
                if (!revokingMcpInFlight) {
                    revokingMcpApp = null
                    revokingMcpError = null
                }
            },
            onConfirm = {
                if (revokingMcpInFlight) return@MembersAgentMcpRevokeDialog
                val capturedAgentId = agentId
                revokingMcpInFlight = true
                revokingMcpError = null
                scope.launch {
                    val res = mcpHost.setMcpAppEnabled(capturedAgentId, pendingRevokeMcp.id, enabled = false)
                    if (currentShownAgentId.value != capturedAgentId) return@launch
                    revokingMcpInFlight = false
                    when (res) {
                        is DataResult.Content -> {
                            revokingMcpApp = null
                            revokingMcpError = null
                            mcpReloadNonce += 1
                        }
                        is DataResult.Error -> {
                            revokingMcpError = (res.error.serverMessage ?: mcpRevokeFailedText) to res.error.traceId
                        }
                        is DataResult.NoPermission -> {
                            revokingMcpError = (res.blocker.serverMessage ?: mcpRevokeFailedText) to res.blocker.traceId
                        }
                        is DataResult.Empty -> {
                            revokingMcpError = mcpRevokeFailedText to null
                        }
                    }
                }
            }
        )
    }
    // Web `revoking && canManageAgentAccess`: this agent's confirmation, listing the grants it
    // still takes as the list now has them (the revoked ones gone).
    val revoking = revokeState.revoking?.takeIf { it.agentId == agentId && canManage }
    if (revoking != null) {
        MembersAgentAppRevokeDialog(
            revoke = revoking,
            grants = detail?.appLogins?.items.orEmpty().filter { it.isActiveGrant && it.id in revoking.grantIds },
            inFlight = revokeState.inFlight,
            onIntent = { intent -> appAccess?.store?.dispatch(intent) },
            agentName = agentDisplayName
        )
    }
    val editingMcpApp = changingMcpApp?.takeIf { canManage && !mcpModelActive }
    if (editingMcpApp != null && mcpHost != null) {
        MembersAgentMcpConnectionDialog(
            agentId = agentId,
            agentDisplayName = agentDisplayName,
            app = editingMcpApp,
            host = mcpHost,
            onDismiss = { changingMcpApp = null },
            onSaved = {
                changingMcpApp = null
                mcpReloadNonce += 1
            }
        )
    }
}

/**
 * What an App can do for an Agent (web `agentAppGrants.ts` `ABILITIES`, slock #14769). The identity
 * scopes together are one ability, signing in as the Agent; [short] reads after "{app} can", [long]
 * names it on its own (a grant's details, the revoke confirmation).
 */
internal enum class MembersAgentAppAbility(val scopes: List<String>, val short: StringResource, val long: StringResource) {
    SignIn(listOf("identity", "openid", "profile"), Res.string.member_app_ability_sign_in, Res.string.member_app_ability_sign_in_long),
    Email(listOf("email"), Res.string.member_app_ability_email, Res.string.member_app_ability_email_long),
    AgentDirectory(listOf("agent:read"), Res.string.member_app_ability_agent_directory, Res.string.member_app_ability_agent_directory_long),
    AgentComputers(listOf("agent_computer:read"), Res.string.member_app_ability_agent_computers, Res.string.member_app_ability_agent_computers_long),
    Events(listOf("agent:event:write"), Res.string.member_app_ability_events, Res.string.member_app_ability_events_long),
    Notifications(
        listOf("agent:notification:write"),
        Res.string.member_app_ability_notifications,
        Res.string.member_app_ability_notifications_long
    ),
    ActionRequests(
        listOf("agent:action_request:write"),
        Res.string.member_app_ability_action_requests,
        Res.string.member_app_ability_action_requests_long
    ),
}

/** One thing a grant lets the App do: a known [ability], or an unknown [rawScope] shown as itself. */
internal data class MembersAgentAppAbilityItem(val ability: MembersAgentAppAbility?, val rawScope: String?)

/** Web `appAbilities`: the abilities behind [scopes], known ones in a fixed order, then unknown scopes as given. */
internal fun membersAgentAppAbilities(scopes: List<String>): List<MembersAgentAppAbilityItem> {
    val unique = scopes.distinct()
    val known = MembersAgentAppAbility.entries
        .filter { ability -> ability.scopes.any { it in unique } }
        .map { MembersAgentAppAbilityItem(ability = it, rawScope = null) }
    val labelled = MembersAgentAppAbility.entries.flatMap { it.scopes }.toSet()
    val unknown = unique.filter { it !in labelled }.map { MembersAgentAppAbilityItem(ability = null, rawScope = it) }
    return known + unknown
}

/** Web `agent.apps.canSummary`: "{app} can {abilities}" across [scopes] (all of an App's grants); null when they name none. */
@Composable
internal fun membersAgentAppCanSummary(appName: String, scopes: List<String>): String? {
    val abilities = membersAgentAppAbilities(scopes)
    if (abilities.isEmpty()) return null
    val words = abilities.map { item -> item.ability?.let { stringResource(it.short) } ?: item.rawScope.orEmpty() }
    return stringResource(Res.string.member_app_can_summary, appName, jointMemberConnectNames(words))
}

/**
 * Web AgentActivityLog `showSubagents` (slock #14961 + Worker v1): always offered when `worker_v1`
 * is on for a Computer agent ([workersEnabled]), or for a runtime that can start sub-agents
 * ([agentRuntimeHasSubagents]) even at 0, else once one has appeared, and always while it is the view.
 */
internal fun membersAgentActivityShowsSubagents(
    runtime: String?,
    subagentCount: Int,
    viewing: Boolean,
    workersEnabled: Boolean = false,
): Boolean =
    workersEnabled || agentRuntimeHasSubagents(runtime) || subagentCount > 0 || viewing

// #89 React parity: agent scope grant list + per-group row definitions.
// Mirrors `packages/shared/src/agentScopes.ts` AGENT_SCOPE_GROUPS. Kept local
// (private to MembersAgentTabs.kt) for now — owner pending whether to lift to
// shared model module if other surfaces need it. Two sections
// ("notifications" / "cli") group 14 grantable scopes into 8 resources;
// each row carries the scope token, a short verbLabel and a one-sentence
// description that mirrors the React `AgentScopeGroup.scopes[]` shape.
private data class MembersAgentScopeRow(
    val scope: String,
    val verbLabel: String,
    val description: String
)

private data class MembersAgentScopeGroup(
    val resource: String,
    val section: String,
    val label: String,
    val description: String,
    val scopes: List<MembersAgentScopeRow>
)

private val membersAgentScopeGroups: List<MembersAgentScopeGroup> = listOf(
    MembersAgentScopeGroup(
        resource = "inbox",
        section = "notifications",
        label = "Inbox",
        description = "Control whether new activity can be delivered to this agent and wake it up.",
        scopes = listOf(
            MembersAgentScopeRow(
                scope = "inbox:receive",
                verbLabel = "Receive notifications",
                description = "Receive new inbox events and wake for activity from other people and agents."
            )
        )
    ),
    MembersAgentScopeGroup(
        resource = "server",
        section = "cli",
        label = "Server",
        description = "Discover channels, members, and other agents in this server.",
        scopes = listOf(
            MembersAgentScopeRow(
                scope = "server:read",
                verbLabel = "Read",
                description = "List channels, members, and agents (slock server info)."
            )
        )
    ),
    MembersAgentScopeGroup(
        resource = "channel",
        section = "cli",
        label = "Channels",
        description = "View channel rosters, join visible public channels, and leave channels the agent is no longer using.",
        scopes = listOf(
            MembersAgentScopeRow("channel:read", "Read", "View channel membership and metadata."),
            MembersAgentScopeRow("channel:join", "Join", "Join visible public channels."),
            MembersAgentScopeRow("channel:leave", "Leave", "Leave channels the agent is no longer using.")
        )
    ),
    MembersAgentScopeGroup(
        resource = "thread",
        section = "cli",
        label = "Threads",
        description = "Follow and unfollow thread updates.",
        scopes = listOf(
            MembersAgentScopeRow("thread:unfollow", "Unfollow", "Unfollow a thread to stop receiving updates.")
        )
    ),
    MembersAgentScopeGroup(
        resource = "message",
        section = "cli",
        label = "Messages",
        description = "Read, search, and send messages across channels, threads, and DMs.",
        scopes = listOf(
            MembersAgentScopeRow("message:read", "Read", "Read / search / resolve messages."),
            MembersAgentScopeRow("message:send", "Send", "Send messages (DM / channel / thread).")
        )
    ),
    MembersAgentScopeGroup(
        resource = "attachment",
        section = "cli",
        label = "Attachments",
        description = "Upload and view file attachments in conversation.",
        scopes = listOf(
            MembersAgentScopeRow("attachment:upload", "Upload", "Upload files to conversation."),
            MembersAgentScopeRow("attachment:view", "View", "View uploaded files in conversation.")
        )
    ),
    MembersAgentScopeGroup(
        resource = "task",
        section = "cli",
        label = "Tasks",
        description = "List, create, and update tasks on the board.",
        scopes = listOf(
            MembersAgentScopeRow("task:read", "Read", "List tasks."),
            MembersAgentScopeRow("task:write", "Write", "Create, claim, unclaim, update tasks.")
        )
    ),
    MembersAgentScopeGroup(
        resource = "knowledge",
        section = "cli",
        label = "Knowledge",
        description = "Read agent manual / knowledge base entries.",
        scopes = listOf(
            MembersAgentScopeRow("knowledge:read", "Read", "Read slock knowledge base entries.")
        )
    ),
    MembersAgentScopeGroup(
        resource = "action",
        section = "cli",
        label = "Actions",
        description = "Prepare action cards for the user to commit.",
        scopes = listOf(
            MembersAgentScopeRow("action:prepare", "Prepare", "Prepare an action card; the human commits the action.")
        )
    )
)

@Composable
private fun MembersAgentScopeGroup.localizedLabel(): String =
    when (resource) {
        "inbox" -> stringResource(Res.string.member_permission_inbox)
        "server" -> stringResource(Res.string.member_permission_server)
        "channel" -> stringResource(Res.string.member_permission_channels)
        "thread" -> stringResource(Res.string.member_permission_threads)
        "message" -> stringResource(Res.string.member_permission_messages)
        "attachment" -> stringResource(Res.string.member_permission_attachments)
        "task" -> stringResource(Res.string.member_permission_tasks)
        "knowledge" -> stringResource(Res.string.member_permission_knowledge)
        "action" -> stringResource(Res.string.member_permission_actions)
        else -> label
    }

@Composable
private fun MembersAgentScopeGroup.localizedDescription(): String =
    when (resource) {
        "inbox" -> stringResource(Res.string.member_permission_inbox_hint)
        "server" -> stringResource(Res.string.member_permission_server_hint)
        "channel" -> stringResource(Res.string.member_permission_channels_hint)
        "thread" -> stringResource(Res.string.member_permission_threads_hint)
        "message" -> stringResource(Res.string.member_permission_messages_hint)
        "attachment" -> stringResource(Res.string.member_permission_attachments_hint)
        "task" -> stringResource(Res.string.member_permission_tasks_hint)
        "knowledge" -> stringResource(Res.string.member_permission_knowledge_hint)
        "action" -> stringResource(Res.string.member_permission_actions_hint)
        else -> description
    }

@Composable
private fun MembersAgentScopeRow.localizedVerbLabel(): String =
    when (scope) {
        "inbox:receive" -> stringResource(Res.string.member_permission_receive)
        "channel:join" -> stringResource(Res.string.member_permission_join)
        "channel:leave" -> stringResource(Res.string.member_permission_leave)
        "thread:unfollow" -> stringResource(Res.string.member_permission_unfollow)
        "message:send" -> stringResource(Res.string.member_permission_send)
        "attachment:upload" -> stringResource(Res.string.member_permission_upload)
        "attachment:view" -> stringResource(Res.string.member_permission_view)
        "task:write" -> stringResource(Res.string.member_permission_write)
        "action:prepare" -> stringResource(Res.string.member_permission_prepare)
        else -> stringResource(Res.string.member_permission_read)
    }

@Composable
private fun MembersAgentScopeRow.localizedDescription(): String =
    when (scope) {
        "inbox:receive" -> stringResource(Res.string.member_permission_receive_hint)
        "server:read" -> stringResource(Res.string.member_permission_server_read_hint)
        "channel:read" -> stringResource(Res.string.member_permission_channel_read_hint)
        "channel:join" -> stringResource(Res.string.member_permission_channel_join_hint)
        "channel:leave" -> stringResource(Res.string.member_permission_channel_leave_hint)
        "thread:unfollow" -> stringResource(Res.string.member_permission_thread_unfollow_hint)
        "message:read" -> stringResource(Res.string.member_permission_message_read_hint)
        "message:send" -> stringResource(Res.string.member_permission_message_send_hint)
        "attachment:upload" -> stringResource(Res.string.member_permission_attachment_upload_hint)
        "attachment:view" -> stringResource(Res.string.member_permission_attachment_view_hint)
        "task:read" -> stringResource(Res.string.member_permission_task_read_hint)
        "task:write" -> stringResource(Res.string.member_permission_task_write_hint)
        "knowledge:read" -> stringResource(Res.string.member_permission_knowledge_read_hint)
        "action:prepare" -> stringResource(Res.string.member_permission_action_prepare_hint)
        else -> description
    }

@Composable
internal fun MembersAgentPermissionsTab(
    member: MemberProfile,
    detail: AgentDetailSnapshot?,
    canManage: Boolean,
    agentsApiClient: build.raft.app.data.RaftAgentsApiClient?,
    initialScopeSet: AgentScopeSet? = null,
    onUnavailableAction: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val errorStrings = localizedErrorPresentationStrings()
    // #89 React parity: mirror `AgentScopesPanel.tsx` state machine.
    // Local state only (per owner 06-25 04:08 — `SharedAgentDetailStore`
    // integration deferred to AD4 #56 lane).
    var serverSet by remember(member.id, initialScopeSet) { mutableStateOf<AgentScopeSet?>(initialScopeSet) }
    var draft by remember(member.id, initialScopeSet) { mutableStateOf(initialScopeSet?.granted?.toSet()) }
    var loading by remember(member.id, initialScopeSet) { mutableStateOf(initialScopeSet == null) }
    var saving by remember(member.id, initialScopeSet) { mutableStateOf(false) }
    var error by remember(member.id, initialScopeSet) { mutableStateOf<String?>(null) }
    var errorTraceId by remember(member.id, initialScopeSet) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val loadPermissionsFailed = stringResource(Res.string.member_error_load_permissions)
    val noPermissionsData = stringResource(Res.string.member_state_no_permissions_data)
    val viewPermissionsForbidden = stringResource(Res.string.member_error_view_permissions)
    val savePermissionsFailed = stringResource(Res.string.member_error_save_permissions)
    val emptyResponse = stringResource(Res.string.member_error_empty_response)
    val savePermissionsForbidden = stringResource(Res.string.member_error_save_permissions_forbidden)
    val resetPermissionsFailed = stringResource(Res.string.member_error_reset_permissions)
    val resetPermissionsForbidden = stringResource(Res.string.member_error_reset_permissions_forbidden)

    suspend fun loadScopes() {
        loading = true
        error = null
        errorTraceId = null
        if (agentsApiClient == null) {
            // Rare: this host wired no agents API client. Simple UX ("Failed to load"), but traced.
            raftLogWarn("RaftMembers", "members_agent_permissions_load_failed reason=no_agents_api_client agentId=${member.id}")
            error = loadPermissionsFailed
            errorTraceId = null
            loading = false
            return
        }
        when (val result = agentsApiClient.agentScopes(member.id)) {
            is DataResult.Content -> {
                serverSet = result.data
                draft = result.data.granted.toSet()
                error = null
                errorTraceId = null
            }
            is DataResult.Error -> {
                error = "$loadPermissionsFailed: ${result.error.userFacingMessage(errorStrings)}"
                errorTraceId = result.error.traceId
            }
            is DataResult.Empty -> {
                error = noPermissionsData
                errorTraceId = null
            }
            is DataResult.NoPermission -> {
                error = viewPermissionsForbidden
                errorTraceId = result.blocker.traceId
            }
        }
        loading = false
    }

    LaunchedEffect(member.id) {
        if (initialScopeSet == null) {
            loadScopes()
        }
    }

    fun toggle(scope: String) {
        val current = draft ?: return
        val next = if (scope in current) current - scope else current + scope
        draft = next
    }

    suspend fun save() {
        val current = draft ?: return
        val currentServer = serverSet ?: return
        if (agentsApiClient == null) return
        saving = true
        error = null
        errorTraceId = null
        when (val result = agentsApiClient.updateAgentScopes(member.id, current.toList())) {
            is DataResult.Content -> {
                serverSet = result.data
                draft = result.data.granted.toSet()
            }
            is DataResult.Error -> {
                error = "$savePermissionsFailed: ${result.error.userFacingMessage(errorStrings)}"
                errorTraceId = result.error.traceId
            }
            is DataResult.Empty -> {
                error = emptyResponse
                errorTraceId = null
            }
            is DataResult.NoPermission -> {
                error = savePermissionsForbidden
                errorTraceId = result.blocker.traceId
            }
        }
        saving = false
    }

    suspend fun resetToDefault() {
        if (agentsApiClient == null) return
        saving = true
        error = null
        errorTraceId = null
        when (val result = agentsApiClient.resetAgentScopes(member.id)) {
            is DataResult.Content -> {
                serverSet = result.data
                draft = result.data.granted.toSet()
            }
            is DataResult.Error -> {
                error = "$resetPermissionsFailed: ${result.error.userFacingMessage(errorStrings)}"
                errorTraceId = result.error.traceId
            }
            is DataResult.Empty -> {
                error = emptyResponse
                errorTraceId = null
            }
            is DataResult.NoPermission -> {
                error = resetPermissionsForbidden
                errorTraceId = result.blocker.traceId
            }
        }
        saving = false
    }

    fun discard() {
        val currentServer = serverSet ?: return
        draft = currentServer.granted.toSet()
    }

    val currentServer = serverSet
    val currentDraft = draft
    val isDirty = currentServer != null && currentDraft != null && !currentDraft.toSet().equals(currentServer.granted.toSet())

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)) {
        if (error != null && currentServer == null) {
            // Initial-load error: brutal warning card + Retry button. Return
            // early after rendering so the rest of the panel is not drawn
            // over the error.
            ErrorBanner(
                text = error ?: "",
                action = stringResource(Res.string.common_retry),
                onAction = { scope.launch { loadScopes() } },
                traceId = errorTraceId,
            )
            return
        }
        if (loading || currentServer == null || currentDraft == null) {
            // Loading state: text "Loading permissions…"
            Text(
                text = stringResource(Res.string.member_state_loading_permissions),
                style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = RaftColor.TextMutedGray,
                modifier = Modifier.padding(RaftAppSpacing.Sm)
            )
            return
        }

        error?.let { message ->
            ErrorBanner(
                text = message,
                traceId = errorTraceId,
            )
        }

        // Mode banner (custom / default)
        val isCustom = currentServer.mode == "custom"
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .raftCardSurface(fill = RaftColor.Card)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isCustom) stringResource(Res.string.member_status_permissions_custom) else stringResource(Res.string.member_status_permissions_default),
                    style = RaftType.Body.withRaftFontWeight(FontWeight.Bold).copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = RaftColor.TextBlack
                )
                Text(
                    text = if (isCustom) stringResource(Res.string.member_hint_permissions_custom) else stringResource(Res.string.member_hint_permissions_default),
                    style = RaftType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = RaftColor.TextMutedGray
                )
            }
            if (isCustom) {
                RaftButton(
                    text = stringResource(Res.string.member_action_use_default),
                    onClick = {
                        scope.launch { resetToDefault() }
                    },
                    enabled = !saving,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md
                )
            }
        }

        // Notifications section
        val notificationGroups = membersAgentScopeGroups.filter { it.section == "notifications" }
        val cliGroups = membersAgentScopeGroups.filter { it.section == "cli" }

        PermissionsSection(title = stringResource(Res.string.member_label_notifications_inbox), description = stringResource(Res.string.member_hint_permissions_notifications), groups = notificationGroups, draft = currentDraft, canManage = canManage, onToggle = ::toggle)
        PermissionsSection(title = stringResource(Res.string.member_role_raft_cli), description = stringResource(Res.string.member_hint_permissions_cli), groups = cliGroups, draft = currentDraft, canManage = canManage, onToggle = ::toggle)

        // Action bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RaftButton(
                text = if (saving) stringResource(Res.string.common_loading) else stringResource(Res.string.member_action_save_permissions),
                onClick = {
                    scope.launch { save() }
                },
                enabled = !saving && isDirty,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg
            )
            RaftButton(
                text = stringResource(Res.string.member_action_discard),
                onClick = ::discard,
                enabled = !saving && isDirty,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Lg
            )
            Text(
                text = stringResource(Res.string.member_label_revision, currentServer.revision.toString()),
                style = RaftType.Caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
                color = RaftColor.TextMutedGray.copy(alpha = 0.4f),
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

@Composable
private fun PermissionsSection(
    title: String,
    description: String,
    groups: List<MembersAgentScopeGroup>,
    draft: Set<String>,
    canManage: Boolean,
    onToggle: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(modifier = Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = RaftType.Body.withRaftFontWeight(FontWeight.Bold).copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = RaftColor.TextBlack
            )
            Text(
                text = description,
                style = RaftType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = RaftColor.TextMutedGray
            )
        }
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEach { group ->
                PermissionsGroupBox(group = group, draft = draft, canManage = canManage, onToggle = onToggle)
            }
        }
    }
}

@Composable
private fun PermissionsGroupBox(
    group: MembersAgentScopeGroup,
    draft: Set<String>,
    canManage: Boolean,
    onToggle: (String) -> Unit
) {
    // raft-ui ListRowGroup: the group's card, a hairline between the header and each scope.
    RaftListRowGroup(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = group.localizedLabel(),
                style = RaftType.Body.withRaftFontWeight(FontWeight.Bold).copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = RaftColor.TextBlack
            )
            Text(
                text = group.localizedDescription(),
                style = RaftType.Caption.copy(fontSize = 10.sp, lineHeight = 14.sp),
                color = RaftColor.TextMutedGray.copy(alpha = 0.5f)
            )
        }
        group.scopes.forEach { row ->
            RaftSeparator()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // One target: the row toggles and carries the checked state; the box only shows it.
                    .raftClickable(onClick = { onToggle(row.scope) }, enabled = canManage, role = Role.Checkbox)
                    .semantics { toggleableState = ToggleableState(row.scope in draft) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RaftCheckboxIndicator(checked = row.scope in draft, enabled = canManage)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = row.localizedVerbLabel(),
                            style = RaftType.Body.withRaftFontWeight(FontWeight.Bold).copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = RaftColor.TextBlack
                        )
                        Text(
                            text = row.scope,
                            style = RaftType.Caption.copy(fontSize = 9.sp, lineHeight = 12.sp),
                            color = RaftColor.TextMutedGray.copy(alpha = 0.5f)
                        )
                    }
                    Text(
                        text = row.localizedDescription(),
                        style = RaftType.Caption.copy(fontSize = 10.sp, lineHeight = 14.sp),
                        color = RaftColor.TextMutedGray.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}

private data class MembersWorkspaceFlatNode(
    val node: RaftWorkspaceNode,
    val depth: Int
)

private fun membersWorkspaceRows(
    nodes: List<RaftWorkspaceNode>,
    expandedDirs: Set<String>,
    loadedDirs: Map<String, List<RaftWorkspaceNode>>
): List<MembersWorkspaceFlatNode> =
    buildList {
        fun visit(current: List<RaftWorkspaceNode>, depth: Int) {
            current.forEach { node ->
                add(MembersWorkspaceFlatNode(node, depth))
                if (node.kind == RaftWorkspaceFileKind.Folder && node.path in expandedDirs) {
                    visit(loadedDirs[node.path] ?: node.children, depth + 1)
                }
            }
        }
        visit(nodes, 0)
    }

private fun RaftWorkspaceNode.membersWorkspaceIconName(expanded: Boolean): String =
    when (kind) {
        RaftWorkspaceFileKind.Folder -> if (expanded) "folder-open" else "folder-closed"
        RaftWorkspaceFileKind.Markdown,
        RaftWorkspaceFileKind.Text -> "file-text"
        RaftWorkspaceFileKind.Image -> "image"
        RaftWorkspaceFileKind.Unsupported -> "file"
    }
