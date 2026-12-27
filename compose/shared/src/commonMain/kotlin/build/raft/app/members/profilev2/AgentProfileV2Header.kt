package build.raft.app.members.profilev2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.AgentLoungeIcon
import build.raft.app.AgentLoungeSystemSymbol
import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftHeaderStackedLines
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPaneAwareBackButton
import build.raft.app.RaftPanelHeadAvatarRing
import build.raft.app.RaftPanelHeadInlineMetaGap
import build.raft.app.RaftSidePaneCloseButton
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.MachineCloudPause
import build.raft.app.data.agentRuntimeControls
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalRaftMembersWideSplitDetail
import build.raft.app.members.MembersRaftAvatar
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.detailHandle
import build.raft.app.members.iconName
import build.raft.app.members.localizedLabel
import build.raft.app.members.raftMembersDetailShowsBack
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import build.raft.app.model.MemberProfile
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.nav.RaftPanePlacement
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.app.raftAvatarKind
import build.raft.app.raftAvatarName
import build.raft.app.resources.*
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.shell.RaftNativeNavBarDecline
import build.raft.app.shell.RaftNativeNavBarHeadSpacer
import build.raft.app.shell.RaftNativeNavBarPlacement
import build.raft.app.shell.RaftNativeNavBarTitleExtras
import build.raft.app.shell.RaftNativeNavBarTitleImageCapture
import build.raft.app.shell.RaftNativeNavBarTitleLeading
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.shell.raftNativeNavBarPublish
import build.raft.app.shell.raftSideColumnActive
import build.raft.app.shell.raftSidePaneShowsBack
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.LocalRaftPaneGridHeadTabs
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.raftPaneGridFitHead
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke

private val AgentProfileV2HeaderContentMargin: Dp = 16.dp

/**
 * Web `agentRuntimeControls` for the grouped profile's head (slock #19555): which of Start, Stop and
 * Restart / Reset it offers now. Runtime control is the profile's own management right, never on an
 * external agent, an App's identity (the App runs it) or an archived agent. Start while it is not
 * running and its Computer is reachable; Stop while it runs, or while it waits on an offline Computer
 * a person did not stop it on; Restart / Reset whenever its Computer is reachable. [online] null
 * (presence not known yet) offers neither Start nor Stop.
 */
internal data class AgentProfileV2HeaderControls(
    val start: Boolean,
    val stop: Boolean,
    val restartReset: Boolean,
    val startDisabled: Boolean = false,
) {
    val startStop: Boolean get() = start || stop
}

internal fun agentProfileV2HeaderControls(
    canManage: Boolean,
    deleted: Boolean,
    appManaged: Boolean,
    isExternalAgent: Boolean,
    online: Boolean?,
    computerOffline: Boolean,
    stoppedByPerson: Boolean,
    cloudPause: MachineCloudPause? = null,
): AgentProfileV2HeaderControls {
    val canControl = canManage && !deleted && !appManaged && !isExternalAgent
    val controls =
        agentRuntimeControls(
            canControl = canControl,
            canStop = canControl,
            online = online,
            computerOffline = computerOffline,
            stoppedByPerson = stoppedByPerson,
            cloudPause = cloudPause,
        )
    return AgentProfileV2HeaderControls(
        start = controls.start,
        stop = controls.stop,
        restartReset = controls.restartReset,
        startDisabled = controls.startDisabled,
    )
}

/** Web `.agent-profile-header-container` `@container (max-width: 480px)`: narrower, the head folds its commands into `⋯`. */
private val AgentProfileV2HeaderInlineActionsMinWidth: Dp = 480.dp

/**
 * Root header for grouped Agent Profile v2: the tabbed profile's head as it is (web
 * `AgentDetailHeader`, slock #19555, artin's option A 2026-12-19).
 * - Always shows the avatar, display name and `@handle`.
 * - Message (named as the footer's button) is its own icon button at every width.
 * - Call, Lounge, Start / Stop and Restart / Reset show as buttons while the head is wider than
 *   480dp and fold into `⋯` when narrower. An App's identity and an archived agent get no runtime
 *   controls; nothing to offer means no `⋯`.
 */
@Composable
internal fun AgentProfileV2RootHeader(
    member: MemberProfile,
    deleted: Boolean,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    onBack: () -> Unit,
    onMessage: (() -> Unit)? = null,
    messageOpening: Boolean = false,
    onCall: (() -> Unit)? = null,
    onOpenLounge: (() -> Unit)? = null,
    loungeOpening: Boolean = false,
    controls: AgentProfileV2HeaderControls = AgentProfileV2HeaderControls(start = false, stop = false, restartReset = false),
    lifecycleBusy: Boolean = false,
    onStartStop: () -> Unit = {},
    onRestartReset: () -> Unit = {},
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val topSafeArea = raftTopSafeAreaPadding()
    val showsBack =
        raftMembersDetailShowsBack(
            sidePaneShowsBack = raftSidePaneShowsBack(),
            inWideSplit = LocalRaftMembersWideSplitDetail.current,
        )
    val paneContext = raftEffectivePaneContext()
    val paneCloses = paneContext.resolveCloseAction() != null
    val startInset = if (showsBack) RaftBackButtonDefaults.EdgeInset else AgentProfileV2HeaderContentMargin
    val endInset = RaftBackButtonDefaults.EdgeInset
    val headerMeta = if (deleted) stringResource(Res.string.member_status_deleted) else member.detailHandle
    // Web: an archived agent's head offers nothing but Back / Close.
    val call = onCall.takeIf { !deleted }
    val lounge = onOpenLounge.takeIf { !deleted }
    val message = onMessage.takeIf { !deleted }
    val runtime = if (deleted) AgentProfileV2HeaderControls(start = false, stop = false, restartReset = false) else controls
    val hasFoldingCommands = call != null || lounge != null || runtime.startStop || runtime.restartReset

    val headRowTabs = LocalRaftPaneGridHeadTabs.current
    val isFullWindowHost =
        paneContext.placement == RaftPanePlacement.FullWindow && !LocalRaftMembersWideSplitDetail.current
    val nativeHeadMapped = isFullWindowHost && headRowTabs == null && !raftSideColumnActive()
    if (isFullWindowHost && !nativeHeadMapped) RaftNativeNavBarDecline()
    val resolvedAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value)
    val fallbackAvatarWireValue =
        remember(member.avatar, member.gravatarHash, member.kind, member.id) {
            member.avatarWireValueForAvatarSlot()
        }
    val nativeTitleLeading =
        RaftNativeNavBarTitleLeading.Avatar(
            label = member.raftAvatarName(),
            avatarWireValue = resolvedAvatarWireValue ?: fallbackAvatarWireValue,
            kind = raftAvatarKind(member.kind),
        )
    var nativeTitleImage by remember(nativeTitleLeading) { mutableStateOf<RaftNativeTabBarAvatar?>(null) }
    val nativeMessageLabel = stringResource(Res.string.member_label_message)
    val nativeCallLabel = stringResource(Res.string.agent_voice_call_action)
    val nativeLoungeLabel = stringResource(Res.string.agent_lounge_label)
    val nativeStartStopAction =
        if (runtime.stop) MembersAgentLifecycleAction.Stop else MembersAgentLifecycleAction.Start
    val nativeStartStopLabel =
        if (runtime.startDisabled) {
            stringResource(Res.string.agent_detail_computer_waking)
        } else {
            nativeStartStopAction.localizedLabel()
        }
    val nativeRestartResetLabel = stringResource(Res.string.member_label_restart_reset)
    val nativeHasReachItems = call != null || lounge != null
    val nativeActions =
        buildList {
            if (message != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "agent-profile-message",
                        label = nativeMessageLabel,
                        systemSymbol = "message",
                        onClick = message,
                        enabled = !messageOpening,
                        placement = RaftNativeNavBarPlacement.Trailing,
                        priority = Int.MAX_VALUE,
                        icon = RaftLucideIconName.DirectMessage,
                    )
                )
            }
            if (call != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "agent-profile-call",
                        label = nativeCallLabel,
                        systemSymbol = "phone",
                        onClick = call,
                        placement = RaftNativeNavBarPlacement.Overflow,
                        icon = RaftLucideIconName.Phone,
                    )
                )
            }
            if (lounge != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "agent-profile-lounge",
                        label = nativeLoungeLabel,
                        systemSymbol = AgentLoungeSystemSymbol,
                        onClick = lounge,
                        enabled = !loungeOpening,
                        placement = RaftNativeNavBarPlacement.Overflow,
                        icon = AgentLoungeIcon,
                    )
                )
            }
            if (runtime.startStop) {
                add(
                    RaftNativeNavBarAction(
                        id = "agent-profile-start-stop",
                        label = nativeStartStopLabel,
                        systemSymbol = if (runtime.stop) "stop.circle" else "play.circle",
                        onClick = onStartStop,
                        enabled = !lifecycleBusy,
                        placement = RaftNativeNavBarPlacement.Overflow,
                        icon = nativeStartStopAction.iconName,
                        dividerBefore = nativeHasReachItems,
                    )
                )
            }
            if (runtime.restartReset) {
                add(
                    RaftNativeNavBarAction(
                        id = "agent-profile-restart-reset",
                        label = nativeRestartResetLabel,
                        systemSymbol = "arrow.counterclockwise",
                        onClick = onRestartReset,
                        enabled = !lifecycleBusy,
                        placement = RaftNativeNavBarPlacement.Overflow,
                        icon = RaftLucideIconName.RotateCcw,
                        dividerBefore = nativeHasReachItems && !runtime.startStop,
                    )
                )
            }
        }
    if (
        nativeHeadMapped &&
        raftNativeNavBarPublish(
            title = member.displayName,
            subtitle = headerMeta.takeIf { it.isNotBlank() },
            actions = nativeActions,
            extras = RaftNativeNavBarTitleExtras(leading = nativeTitleLeading),
            onBack = onBack.takeIf { showsBack },
            interceptsBack = false,
            titleImage = nativeTitleImage,
        )
    ) {
        RaftNativeNavBarHeadSpacer(
            bridge = LocalRaftNativeNavBar.current!!,
            modifier = Modifier.fillMaxWidth(),
            liveTop = topSafeArea,
        ) {
            RaftNativeNavBarTitleImageCapture(nativeTitleLeading) { nativeTitleImage = it }
        }
        return
    }

    Column(
        modifier =
            Modifier
                .raftSlot("panel-header")
                .raftPaneGridFitHead()
                .fillMaxWidth()
                .background(colors.layerCanvas)
                .padding(top = topSafeArea)
                .testTag("agent-profile-v2-header"),
    ) {
        CompositionLocalProvider(LocalRaftBarButtons provides true) {
            BoxWithConstraints(Modifier.fillMaxWidth().raftSafeAreaHorizontalPadding()) {
                val inlineActions = maxWidth > AgentProfileV2HeaderInlineActionsMinWidth
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(RaftTheme.controls.headHeight - RaftStroke.Hairline)
                            .padding(start = startInset, end = endInset),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                ) {
                    if (showsBack) {
                        Box(Modifier.testTag("agent-mobile-back")) {
                            RaftPaneAwareBackButton(onClick = onBack)
                        }
                    }
                    Row(
                        modifier = Modifier.weight(1f).testTag("agent-profile-v2-identity"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    ) {
                        Box(Modifier.padding(horizontal = RaftPanelHeadAvatarRing).testTag("agent-profile-v2-header-avatar")) {
                            MembersRaftAvatar(
                                member = member,
                                size = RaftTheme.controls.headAvatar,
                                memberAvatarResolver = memberAvatarResolver,
                            )
                        }
                        if (RaftTheme.scale == RaftScale.Wide && headerMeta.isNotBlank()) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(RaftPanelHeadInlineMetaGap),
                            ) {
                                RaftText(
                                    text = member.displayName,
                                    modifier = Modifier.alignByBaseline().testTag("agent-profile-v2-header-name"),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                RaftText(
                                    text = headerMeta,
                                    modifier = Modifier.weight(1f).alignByBaseline().testTag("agent-profile-v2-header-meta"),
                                    style = if (deleted) typography.caption else typography.monoMeta.copy(lineHeight = typography.caption.lineHeight),
                                    color = if (deleted) colors.dangerStrong else colors.foregroundHint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            RaftHeaderStackedLines(
                                modifier = Modifier.weight(1f),
                                secondary =
                                    headerMeta.takeIf { it.isNotBlank() }?.let { meta ->
                                        {
                                            RaftText(
                                                text = meta,
                                                modifier = Modifier.testTag("agent-profile-v2-header-meta"),
                                                style = if (deleted) typography.caption else typography.monoMeta.copy(lineHeight = typography.caption.lineHeight),
                                                color = if (deleted) colors.dangerStrong else colors.foregroundHint,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                            ) {
                                RaftText(
                                    text = member.displayName,
                                    modifier = Modifier.testTag("agent-profile-v2-header-name"),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (message != null) {
                            val messageLabel = stringResource(Res.string.member_label_message)
                            RaftIconButton(
                                onClick = message,
                                tooltip = messageLabel,
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Lg,
                                loading = messageOpening,
                                modifier = Modifier.testTag("agent-profile-message"),
                            ) {
                                RaftContentLucideIcon(RaftLucideIconName.DirectMessage, size = RaftTheme.controls.barIconSize)
                            }
                        }
                        if (hasFoldingCommands && inlineActions) {
                            AgentProfileV2InlineActions(
                                onCall = call,
                                onOpenLounge = lounge,
                                loungeOpening = loungeOpening,
                                controls = runtime,
                                lifecycleBusy = lifecycleBusy,
                                onStartStop = onStartStop,
                                onRestartReset = onRestartReset,
                            )
                        } else if (hasFoldingCommands) {
                            AgentProfileV2OverflowMenu(
                                onCall = call,
                                onOpenLounge = lounge,
                                loungeOpening = loungeOpening,
                                controls = runtime,
                                lifecycleBusy = lifecycleBusy,
                                onStartStop = onStartStop,
                                onRestartReset = onRestartReset,
                            )
                        }
                        if (paneCloses) {
                            RaftSidePaneCloseButton()
                        }
                    }
                }
            }
        }
        RaftSeparator()
    }
}

/** Web `AgentProfileOverflowMenu` `agent-profile-inline-actions`: the head's commands as buttons, with room. */
@Composable
private fun AgentProfileV2InlineActions(
    onCall: (() -> Unit)?,
    onOpenLounge: (() -> Unit)?,
    loungeOpening: Boolean,
    controls: AgentProfileV2HeaderControls,
    lifecycleBusy: Boolean,
    onStartStop: () -> Unit,
    onRestartReset: () -> Unit,
) {
    Row(
        modifier = Modifier.testTag("agent-profile-inline-actions"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onCall != null) {
            RaftIconButton(
                onClick = onCall,
                tooltip = stringResource(Res.string.agent_voice_call_action),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                modifier = Modifier.testTag("agent-profile-inline-call"),
            ) {
                RaftContentLucideIcon(RaftLucideIconName.Phone, size = RaftTheme.controls.barIconSize)
            }
        }
        if (onOpenLounge != null) {
            RaftIconButton(
                onClick = onOpenLounge,
                tooltip = stringResource(Res.string.agent_lounge_label),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                loading = loungeOpening,
                modifier = Modifier.testTag("agent-profile-inline-lounge"),
            ) {
                RaftContentLucideIcon(AgentLoungeIcon, size = RaftTheme.controls.barIconSize)
            }
        }
        if (controls.startStop) {
            val action = if (controls.stop) MembersAgentLifecycleAction.Stop else MembersAgentLifecycleAction.Start
            RaftIconButton(
                onClick = onStartStop,
                tooltip = controls.startStopHeaderLabel(),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                enabled = !lifecycleBusy && !controls.startDisabled,
                modifier = Modifier.testTag("agent-profile-inline-start-stop"),
            ) {
                RaftContentLucideIcon(action.iconName, size = RaftTheme.controls.barIconSize)
            }
        }
        if (controls.restartReset) {
            RaftIconButton(
                onClick = onRestartReset,
                tooltip = stringResource(Res.string.member_label_restart_reset),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                enabled = !lifecycleBusy,
                modifier = Modifier.testTag("agent-profile-inline-restart-reset"),
            ) {
                RaftContentLucideIcon(RaftLucideIconName.RotateCcw, size = RaftTheme.controls.barIconSize)
            }
        }
    }
}

/**
 * Web `AgentProfileOverflowMenu` `⋯` on a narrow head (slock #19555): reach the agent (Call, Lounge),
 * then its runtime (Start / Stop, Restart / Reset), a divider only between groups with items.
 */
@Composable
private fun AgentProfileV2OverflowMenu(
    onCall: (() -> Unit)?,
    onOpenLounge: (() -> Unit)?,
    loungeOpening: Boolean,
    controls: AgentProfileV2HeaderControls,
    lifecycleBusy: Boolean,
    onStartStop: () -> Unit,
    onRestartReset: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val moreLabel = stringResource(Res.string.tab_more)
    val hasReachItems = onCall != null || onOpenLounge != null
    val hasRuntimeItems = controls.startStop || controls.restartReset
    Box {
        RaftIconButton(
            onClick = { menuOpen = !menuOpen },
            tooltip = moreLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Lg,
            loading = loungeOpening,
            modifier = Modifier.testTag("agent-profile-overflow-trigger"),
        ) {
            RaftContentLucideIcon(RaftLucideIconName.EllipsisVertical, size = RaftTheme.controls.barIconSize)
        }
        RaftDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            alignEnd = true,
            modifier = Modifier.testTag("agent-profile-overflow-menu"),
        ) {
            if (onCall != null) {
                RaftMenuItem(
                    text = stringResource(Res.string.agent_voice_call_action),
                    onClick = {
                        menuOpen = false
                        onCall()
                    },
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Phone) },
                    modifier = Modifier.testTag("agent-profile-overflow-call"),
                )
            }
            if (onOpenLounge != null) {
                RaftMenuItem(
                    text = stringResource(Res.string.agent_lounge_label),
                    onClick = {
                        menuOpen = false
                        onOpenLounge()
                    },
                    leadingIcon = { RaftSlotIcon(AgentLoungeIcon) },
                    modifier = Modifier.testTag("agent-profile-overflow-lounge"),
                )
            }
            if (hasReachItems && hasRuntimeItems) {
                RaftMenuSeparator()
            }
            if (controls.startStop) {
                val action = if (controls.stop) MembersAgentLifecycleAction.Stop else MembersAgentLifecycleAction.Start
                RaftMenuItem(
                    text = controls.startStopHeaderLabel(),
                    onClick = {
                        menuOpen = false
                        onStartStop()
                    },
                    enabled = !lifecycleBusy && !controls.startDisabled,
                    leadingIcon = { RaftSlotIcon(action.iconName) },
                    modifier = Modifier.testTag("agent-profile-overflow-start-stop"),
                )
            }
            if (controls.restartReset) {
                RaftMenuItem(
                    text = stringResource(Res.string.member_label_restart_reset),
                    onClick = {
                        menuOpen = false
                        onRestartReset()
                    },
                    enabled = !lifecycleBusy,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RotateCcw) },
                    modifier = Modifier.testTag("agent-profile-overflow-restart-reset"),
                )
            }
        }
    }
}

@Composable
private fun AgentProfileV2HeaderControls.startStopHeaderLabel(): String =
    when {
        stop -> stringResource(Res.string.member_action_stop_agent)
        startDisabled -> stringResource(Res.string.agent_detail_computer_waking)
        else -> stringResource(Res.string.member_action_start_agent)
    }

/**
 * Pushed sub-page header (web `AgentProfilePushedPage`, slock #19341): Back returns to the
 * grouped profile root page, centered/leading title names the pushed section.
 */
@Composable
internal fun AgentProfileV2PushedPageHeader(
    title: String,
    onBack: () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val topSafeArea = raftTopSafeAreaPadding()
    val paneContext = raftEffectivePaneContext()
    val paneCloses = paneContext.resolveCloseAction() != null
    val headRowTabs = LocalRaftPaneGridHeadTabs.current
    val isFullWindowHost =
        paneContext.placement == RaftPanePlacement.FullWindow && !LocalRaftMembersWideSplitDetail.current
    val nativeHeadMapped = isFullWindowHost && headRowTabs == null && !raftSideColumnActive()
    if (isFullWindowHost && !nativeHeadMapped) RaftNativeNavBarDecline()
    if (
        nativeHeadMapped &&
        raftNativeNavBarPublish(
            title = title,
            subtitle = null,
            actions = emptyList(),
            onBack = onBack,
            interceptsBack = true,
        )
    ) {
        RaftNativeNavBarHeadSpacer(
            bridge = LocalRaftNativeNavBar.current!!,
            modifier = Modifier.fillMaxWidth(),
            liveTop = topSafeArea,
        )
        return
    }

    Column(
        modifier =
            Modifier
                .raftSlot("panel-header")
                .raftPaneGridFitHead()
                .fillMaxWidth()
                .background(colors.layerCanvas)
                .padding(top = topSafeArea)
                .testTag("agent-profile-v2-pushed-header"),
    ) {
        CompositionLocalProvider(LocalRaftBarButtons provides true) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .raftSafeAreaHorizontalPadding()
                        .height(RaftTheme.controls.headHeight - RaftStroke.Hairline)
                        .padding(start = RaftBackButtonDefaults.EdgeInset, end = RaftBackButtonDefaults.EdgeInset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            ) {
                Box(Modifier.testTag("agent-profile-v2-pushed-back")) {
                    RaftPaneAwareBackButton(onClick = onBack)
                }
                RaftText(
                    text = title,
                    style = typography.headline,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("agent-profile-v2-pushed-title"),
                )
                if (paneCloses) {
                    RaftSidePaneCloseButton()
                }
            }
        }
        RaftSeparator()
    }
}

/**
 * Pinned footer on the grouped profile root page (web `PanelFooter`, slock #19341):
 * primary Message button and optional outline Call button.
 */
@Composable
internal fun AgentProfileV2Footer(
    onMessage: () -> Unit,
    messageLoading: Boolean,
    onCall: (() -> Unit)?,
    bottomSafeArea: Dp,
) {
    val colors = RaftTheme.colors
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.layerCanvas)
                .testTag("agent-profile-footer"),
    ) {
        RaftSeparator()
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = bottomSafeArea),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftButton(
                text = stringResource(Res.string.member_label_message),
                onClick = onMessage,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Md,
                loading = messageLoading,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.DirectMessage) },
                modifier = Modifier.weight(1f).testTag("agent-profile-footer-message"),
            )
            if (onCall != null) {
                RaftButton(
                    text = stringResource(Res.string.agent_voice_call_action),
                    onClick = onCall,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Phone) },
                    modifier = Modifier.weight(1f).testTag("agent-profile-footer-call"),
                )
            }
        }
    }
}
