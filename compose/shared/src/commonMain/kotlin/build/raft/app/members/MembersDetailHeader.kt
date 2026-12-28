package build.raft.app.members

import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.components.LocalRaftPaneGridHeadTabs
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftPaneGridHeadRowTabs
import build.raft.designsystem.components.raftPaneGridFitHead
import build.raft.designsystem.components.raftPaneGridHeadShownActions
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.shell.RaftNativeNavBarHeadSpacer
import build.raft.app.shell.RaftNativeNavBarPlacement
import build.raft.app.shell.RaftNativeNavBarTitleExtras
import build.raft.app.shell.RaftNativeNavBarTitleImageCapture
import build.raft.app.shell.RaftNativeNavBarTitleLeading
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.shell.raftNativeNavBarPublish
import build.raft.app.shell.raftSidePaneShowsBack
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.app.thread.formatTimestampLabel
import build.raft.app.thread.icon
import build.raft.app.thread.localizedLabel
import build.raft.app.userFacingMessage
import build.raft.app.withRaftFontWeight
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.setValue
import build.raft.app.components.raftSoftWash
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.raftCardSurface
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabStrip
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.app.components.RaftCheckMarker
import build.raft.app.components.RaftCheckMarkerShape
import build.raft.app.components.RaftCheckMarkerTone
import build.raft.app.data.AgentServerMoveDestinationView
import build.raft.app.data.AgentServerMoveState
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.isActiveServerMove
import build.raft.app.agents.AgentServerMoveTestTags
import build.raft.app.data.AgentArchiveWorkspaceChoice
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.DataResult
import build.raft.app.data.ScreenError
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.avatarWireValueForAvatarSlot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.zIndex
import build.raft.app.AgentLoungeIcon
import build.raft.app.AgentLoungeSystemSymbol
import build.raft.app.AgentLoungeTestTags
import build.raft.app.AgentRuntimeErrorDisplay
import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.RaftAppAvatarSticker
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftColor
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftHeaderStackedLines
import build.raft.app.RaftDialogFooter
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPaneAwareBackButton
import build.raft.app.RaftPanelHeadAvatarRing
import build.raft.app.RaftPanelHeadInlineMetaGap
import build.raft.app.RaftPopoverAnchor
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.RaftSidePaneCloseButton
import build.raft.app.RaftTopPageHeader
import build.raft.app.RaftTopPageHeaderBackContentSpacing
import build.raft.app.RaftTopPageHeaderContentEndPadding
import build.raft.app.RaftTraceIdNote
import build.raft.app.RaftType
import build.raft.app.RaftUnifiedDialog
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftPanelNotice
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import build.raft.designsystem.components.raftDetectDragGesturesAfterHold
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.rememberRaftCopyAction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.sp
import build.raft.app.data.map
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.localizedLabel
import build.raft.app.members.iconName
import build.raft.app.members.localizedLabel
import build.raft.app.model.isExternalAgentRuntime
import build.raft.app.raftArgbHex
import build.raft.app.raftAvatarCacheSubject
import build.raft.app.raftAvatarKind
import build.raft.app.raftAvatarName
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.resolve
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import androidx.compose.ui.semantics.selected

// raft-ui PanelHeader: Back and the trailing action are bar buttons whose glyphs land on the
// 16dp content line (5dp from the edges with a phone's 44dp buttons, 8 with the wide touch head's 36).
private val MembersHumanHeaderEdgeInset: Dp
    @Composable @ReadOnlyComposable
    get() = RaftTheme.controls.barEdgeInset

// A profile head that starts without Back (the first page of the wide layout's profile column):
// the avatar on the 16dp content margin (raft-ui head edges), as the channel details' title under it.
private val MembersHeaderContentMargin = 16.dp

/**
 * The human profile head (web HumanDetailPanel `PanelHeader`): Back, the `md` avatar sticker,
 * the name (PanelTitle) over the `@handle` (Space Mono 12/16 hint), and the Message action
 * as a ghost PanelAction. In the wide layout's profile column (a closable supporting pane via
 * [raftEffectivePaneContext]) the head ends in the pane's Close and has Back only over a page of
 * the cell's own stack.
 */
@Composable
internal fun MembersHumanDetailHeader(
    member: MemberProfile,
    currentUserId: String?,
    currentServerId: String?,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    viewerRole: String? = null,
    onBack: () -> Unit,
    onOpenDirectMessage: () -> Unit,
    directMessageOpening: Boolean = false
) {
    val canMessage =
        membersDirectMessageEligibility(
            member = member,
            currentUserId = currentUserId,
            currentServerId = currentServerId,
            viewerRole = viewerRole
        ) != MembersDirectMessageEligibility.Unavailable
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val messageLabel = stringResource(Res.string.member_label_message)
    val showsBack =
        raftMembersDetailShowsBack(
            sidePaneShowsBack = raftSidePaneShowsBack(),
            inWideSplit = LocalRaftMembersWideSplitDetail.current,
        )
    val paneCloses = raftEffectivePaneContext().resolveCloseAction() != null
    val headRowTabs = LocalRaftPaneGridHeadTabs.current
    val messageButton: @Composable () -> Unit = {
        RaftIconButton(
            onClick = onOpenDirectMessage,
            tooltip = messageLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Lg,
            loading = directMessageOpening
        ) {
            // raft-ui `DirectMessageIcon`, 22px (web HumanDetailPanel).
            MembersHumanGlyph(RaftLucideIconName.DirectMessage, RaftTheme.controls.barIconSize)
        }
    }
    val resolvedHumanAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value)
    val fallbackHumanAvatarWireValue =
        remember(member.avatar, member.gravatarHash, member.kind, member.id) {
            member.avatarWireValueForAvatarSlot()
        }
    val fullWindow = !LocalRaftMembersWideSplitDetail.current && !paneCloses
    val nativeHumanLeading =
        if (fullWindow) {
            RaftNativeNavBarTitleLeading.Avatar(
                label = member.raftAvatarName(),
                avatarWireValue = resolvedHumanAvatarWireValue ?: fallbackHumanAvatarWireValue,
                kind = raftAvatarKind(member.kind),
            )
        } else {
            null
        }
    RaftTopPageHeader(
        title = member.displayName,
        titleCopyText = member.displayName.takeIf { it.isNotBlank() },
        // PROTOTYPE (native nav bar): the @handle under the name, avatar when full-window, Message as the bar button.
        nativeSubtitle = member.detailHandle,
        nativeTitleExtras =
            RaftNativeNavBarTitleExtras(
                leading = nativeHumanLeading,
                copyText = member.displayName.takeIf { it.isNotBlank() },
            ),
        nativeActions =
            if (canMessage) {
                listOf(
                    RaftNativeNavBarAction(
                        id = "member-message",
                        label = messageLabel,
                        systemSymbol = "message",
                        onClick = onOpenDirectMessage,
                        enabled = !directMessageOpening,
                        icon = RaftLucideIconName.DirectMessage,
                    )
                )
            } else {
                emptyList()
            },
        nativeOnBack = onBack.takeIf { showsBack },
        backgroundColor = RaftColor.Canvas,
        contentStartPadding = if (showsBack) MembersHumanHeaderEdgeInset else MembersHeaderContentMargin,
        contentEndPadding = if (canMessage || paneCloses) MembersHumanHeaderEdgeInset else RaftTopPageHeaderContentEndPadding,
        contentSpacing = RaftTopPageHeaderBackContentSpacing,
        showBodyTopBanner = false,
        titleLeadingContent = {
            if (showsBack) RaftPaneAwareBackButton(onClick = onBack)
            if (headRowTabs == null) {
                Box(Modifier.padding(horizontal = RaftPanelHeadAvatarRing)) {
                    MembersStickerAvatar(member, RaftTheme.controls.headAvatar, memberAvatarResolver)
                }
            }
        },
        titleContent = {
            if (RaftTheme.scale == RaftScale.Wide && member.detailHandle.isNotBlank()) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(RaftPanelHeadInlineMetaGap),
                ) {
                    RaftText(
                        text = member.displayName,
                        style = typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alignByBaseline().raftCopyable(member.displayName)
                    )
                    RaftText(
                        text = member.detailHandle,
                        style = typography.monoMeta,
                        color = colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).alignByBaseline().raftCopyable(member.detailHandle)
                    )
                }
            } else {
                RaftHeaderStackedLines(
                    modifier = Modifier.weight(1f),
                    secondary = {
                        RaftText(
                            text = member.detailHandle,
                            style = typography.monoMeta,
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.raftCopyable(member.detailHandle)
                        )
                    },
                ) {
                    RaftText(
                        text = member.displayName,
                        style = typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.raftCopyable(member.displayName)
                    )
                }
            }
        },
        trailingContent =
            when {
                paneCloses -> {
                    {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (canMessage) messageButton()
                            RaftSidePaneCloseButton()
                        }
                    }
                }
                canMessage -> {
                    { messageButton() }
                }
                else -> null
            }
    )
}

@Composable
internal fun MembersDetailHeader(
    member: MemberProfile,
    currentUserId: String?,
    currentServerId: String?,
    detail: AgentDetailSnapshot?,
    deleted: Boolean,
    canManage: Boolean,
    /** Web `canPauseAssistant`: server owner/admin viewing another member's active personal assistant. */
    canPauseAssistant: Boolean = false,
    /** Web `canMessageAgent`: false for an agent of another server of a joint channel. */
    canMessage: Boolean = true,
    agentStatusIndicatorState: RaftAgentStatusIndicatorState?,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    onBack: () -> Unit,
    onOpenDirectMessage: () -> Unit,
    directMessageOpening: Boolean = false,
    /** Starts a voice call to this agent (#wg-mobile-sync:#480); null hides the action. */
    onStartCall: (() -> Unit)? = null,
    /** Agent Lounge v0: opens the agent's Lounge; null hides the action (flag off, Guest, or no Lounge for it). */
    onOpenLounge: (() -> Unit)? = null,
    loungeOpening: Boolean = false,
    onCopyMemberId: () -> Unit,
    onManagementMenuAnchorResolverReady: (RaftPopoverAnchorResolver) -> Unit,
    onRequestManagementMenu: (RaftPopoverAnchor?) -> Unit
) {
    val summary = detail?.summary
    val directMessageEligibility =
        if (!canMessage) {
            MembersDirectMessageEligibility.Unavailable
        } else {
            membersDirectMessageEligibility(
                member = member,
                currentUserId = currentUserId,
                currentServerId = currentServerId,
                deleted = deleted
            )
        }
    val threeDotButtonAnchor =
        remember(member.id.value) { RaftLiveRootAnchorRef(identity = "member:${member.id.value}:management") }
    val threeDotButtonAnchorResolver =
        remember(threeDotButtonAnchor) { threeDotButtonAnchor.currentCaptureResolver(RaftPopoverLocalPoint.BottomEnd) }
    val currentOnManagementMenuAnchorResolverReady by
        rememberUpdatedState(onManagementMenuAnchorResolverReady)
    val headerMetaLabel =
        when {
            deleted -> stringResource(Res.string.member_status_deleted)
            // Web AgentDetailHeader: the weaker @handle under the name (cindyz #737), in mono.
            member.kind == MemberKind.Agent -> member.detailHandle
            else -> null
        }
    val topSafeArea = raftTopSafeAreaPadding()
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    // PROTOTYPE (native nav bar): name and meta on the host bar, Message and the management ⋯ as
    // its buttons. The ⋯ opens the same management menu, anchored under the bar's trailing edge.
    val nativeCallLabel = stringResource(Res.string.agent_voice_call_action)
    val nativeMessageLabel = stringResource(Res.string.member_label_message)
    val nativeLoungeLabel = stringResource(Res.string.agent_lounge_label)
    val nativeMoreLabel = stringResource(Res.string.tab_more)
    val nativeManageLabel = stringResource(Res.string.settings_title)
    val nativeBar = LocalRaftNativeNavBar.current
    val headRowTabs = LocalRaftPaneGridHeadTabs.current
    val paneContext = raftEffectivePaneContext()
    val paneCloses = paneContext.resolveCloseAction() != null
    val fullWindow = !LocalRaftMembersWideSplitDetail.current && !paneContext.isEmbeddedInWidePane && !paneCloses
    val showsBack =
        raftMembersDetailShowsBack(
            sidePaneShowsBack = raftSidePaneShowsBack(),
            inWideSplit = LocalRaftMembersWideSplitDetail.current,
        )
    val resolvedAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value)
    val fallbackAvatarWireValue =
        remember(member.avatar, member.gravatarHash, member.kind, member.id) {
            member.avatarWireValueForAvatarSlot()
        }
    val nativeTitleLeading =
        if (fullWindow) {
            RaftNativeNavBarTitleLeading.Avatar(
                label = member.raftAvatarName(),
                avatarWireValue = resolvedAvatarWireValue ?: fallbackAvatarWireValue,
                kind = raftAvatarKind(member.kind),
            )
        } else {
            null
        }
    var nativeTitleImage by remember(nativeTitleLeading) { mutableStateOf<RaftNativeTabBarAvatar?>(null) }
    val nativeCopyAction = rememberRaftCopyAction()
    val nativeActions =
        membersDetailNativeNavBarActions(
            callLabel = nativeCallLabel,
            onStartCall = onStartCall,
            loungeLabel = nativeLoungeLabel,
            onOpenLounge = onOpenLounge,
            loungeOpening = loungeOpening,
            messageLabel = nativeMessageLabel,
            onOpenDirectMessage =
                onOpenDirectMessage.takeIf { directMessageEligibility != MembersDirectMessageEligibility.Unavailable },
            directMessageOpening = directMessageOpening,
            moreLabel = nativeMoreLabel,
            manageLabel = nativeManageLabel,
            onRequestManagementMenu =
                if (member.kind == MemberKind.Agent && !deleted && (canManage || canPauseAssistant)) {
                    { onRequestManagementMenu(threeDotButtonAnchorResolver.resolve()) }
                } else {
                    null
                },
        )
    if (
        headRowTabs == null &&
        fullWindow &&
        nativeBar != null &&
        raftNativeNavBarPublish(
            title = member.displayName,
            subtitle = headerMetaLabel,
            actions = nativeActions,
            extras =
                RaftNativeNavBarTitleExtras(
                    leading = nativeTitleLeading,
                    copyText = member.displayName.takeIf { it.isNotBlank() },
                ),
            onBack = onBack.takeIf { showsBack },
            titleImage = nativeTitleImage,
            onTitleCopy = nativeCopyAction,
        )
    ) {
        RaftNativeNavBarHeadSpacer(
            bridge = nativeBar,
            modifier = Modifier.fillMaxWidth(),
            liveTop = topSafeArea,
        ) {
            if (nativeTitleLeading != null) {
                RaftNativeNavBarTitleImageCapture(nativeTitleLeading) { nativeTitleImage = it }
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp)
                    .size(1.dp)
                    .raftCaptureLiveRootAnchor(threeDotButtonAnchor) {
                        currentOnManagementMenuAnchorResolverReady(threeDotButtonAnchorResolver)
                    }
            )
        }
        return
    }
    // raft-ui ProfilePanelHeader on a phone: a 56dp head on `layer-canvas` with a `line-seam`
    // under it; Back, the 35dp avatar, the title (`text-headline` bold) over one line of
    // meta (`text-caption`, `foreground-hint`), then 44dp ghost PanelActions 2dp apart.
    // The web head's Start / Stop and Restart / Reset sit in the More menu at phone width.
    // In the wide layout's profile column (a side pane) the actions end in the pane's Close, and
    // Back shows only over a page of the cell's own stack (raftSidePaneHeadButtons).
    // The web's names on the head's parts (raft-ui `data-slot`, page `data-testid`), for the
    // visual-testing component comparison.
    Column(
        modifier = Modifier
            .raftSlot("panel-header")
            .raftPaneGridFitHead()
            .fillMaxWidth()
            .background(colors.layerCanvas)
            .padding(top = topSafeArea)
    ) {
        // The head's icon-lg buttons are bar buttons: 28dp under a mouse or trackpad (sizing v12).
        CompositionLocalProvider(LocalRaftBarButtons provides true) {
            BoxWithConstraints(Modifier.fillMaxWidth().raftSafeAreaHorizontalPadding()) {
                val startInset = if (showsBack) RaftBackButtonDefaults.EdgeInset else MembersHeaderContentMargin
                val endInset = RaftBackButtonDefaults.EdgeInset
                val hasCall = onStartCall != null
                val hasLounge = onOpenLounge != null
                val hasMessage = directMessageEligibility != MembersDirectMessageEligibility.Unavailable
                val hasMore = member.kind == MemberKind.Agent && !deleted && (canManage || canPauseAssistant)
                val ownCount = (if (hasCall) 1 else 0) + (if (hasLounge) 1 else 0) + (if (hasMessage) 1 else 0)
                val shownOwn =
                    if (headRowTabs != null) {
                        raftPaneGridHeadShownActions(
                            widthDp = maxWidth.value,
                            leadButtons = if (showsBack) 1 else 0,
                            own = ownCount,
                            controls = (if (hasMore) 1 else 0) + (if (paneCloses) 1 else 0),
                            menuItems = 0,
                            tabs = true,
                            buttonDp = RaftTheme.controls.barButtonSize.value,
                            startDp = startInset.value,
                            endDp = endInset.value,
                            gapDp = 2f,
                            leadDp = RaftTheme.controls.barButtonSize.value + RaftAppSpacing.Sm.value,
                            titleGapDp = RaftAppSpacing.Sm.value,
                        )
                    } else {
                        ownCount
                    }
                val showCall = hasCall && shownOwn >= 1
                val loungeSlot = if (hasCall) 2 else 1
                val showLounge = hasLounge && shownOwn >= loungeSlot
                val messageSlot = (if (hasCall) 1 else 0) + (if (hasLounge) 1 else 0) + 1
                val showMessage = hasMessage && shownOwn >= messageSlot
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // 56 with a finger, 44 under a mouse or trackpad (sizing v12, raft-ui 0.65 desktop density).
                        .height(RaftTheme.controls.headHeight - RaftStroke.Hairline)
                        // 5dp for a finger's 44dp buttons; 10dp for the 28dp bar buttons (sizing v12). Without
                        // Back the avatar starts on the 16dp content margin.
                        .padding(start = startInset, end = endInset),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
                ) {
                    if (showsBack) Box(Modifier.testTag("agent-mobile-back")) { RaftPaneAwareBackButton(onClick = onBack) }
                    if (headRowTabs != null) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            RaftPaneGridHeadRowTabs(
                                tabs = headRowTabs,
                                contentDescription = stringResource(Res.string.pane_grid_row_tabs),
                            )
                        }
                    } else {
                        // The web's panel head shows the avatar only; it is changed from the profile hero.
                        Box(Modifier.padding(horizontal = RaftPanelHeadAvatarRing)) {
                            MembersRaftAvatar(
                                member = member,
                                size = RaftTheme.controls.headAvatar,
                                memberAvatarResolver = memberAvatarResolver
                            )
                        }
                        if (RaftTheme.scale == RaftScale.Wide && !headerMetaLabel.isNullOrBlank()) {
                            // raft-design desktop-density rule 2: wide heads place meta on the title's baseline.
                            Row(
                                modifier = Modifier.raftSlot("panel-header-content").weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(RaftPanelHeadInlineMetaGap),
                            ) {
                                RaftText(
                                    text = member.displayName,
                                    modifier = Modifier.raftSlot("panel-title").alignByBaseline(),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                RaftText(
                                    text = headerMetaLabel,
                                    modifier = Modifier.raftSlot("panel-meta").weight(1f).alignByBaseline(),
                                    style = if (deleted) typography.caption else typography.monoMeta.copy(lineHeight = typography.caption.lineHeight),
                                    color = if (deleted) colors.dangerStrong else colors.foregroundHint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            RaftHeaderStackedLines(
                                modifier = Modifier.raftSlot("panel-header-content").weight(1f),
                                secondary =
                                    headerMetaLabel?.takeIf { it.isNotBlank() }?.let { meta ->
                                        {
                                            RaftText(
                                                text = meta,
                                                modifier = Modifier.raftSlot("panel-meta"),
                                                style = if (deleted) typography.caption else typography.monoMeta.copy(lineHeight = typography.caption.lineHeight),
                                                color = if (deleted) colors.dangerStrong else colors.foregroundHint,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                            ) {
                                RaftText(
                                    text = member.displayName,
                                    modifier = Modifier.raftSlot("panel-title"),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.raftSlot("panel-actions"),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Voice call (web AgentProfileOverflowMenu `agent-profile-inline-call`):
                        // Call action inline in the head, before Lounge and Message.
                        if (showCall && onStartCall != null) {
                            RaftIconButton(
                                onClick = onStartCall,
                                tooltip = nativeCallLabel,
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Lg,
                                modifier = Modifier.testTag("agent-profile-call"),
                            ) {
                                RaftContentLucideIcon(RaftLucideIconName.Phone, size = RaftTheme.controls.barIconSize)
                            }
                        }
                        // Agent Lounge v0 (web AgentProfileOverflowMenu `agent-profile-inline-lounge`): the
                        // Lounge button inline in the head, before Message.
                        if (showLounge && onOpenLounge != null) {
                            RaftIconButton(
                                onClick = onOpenLounge,
                                tooltip = nativeLoungeLabel,
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Lg,
                                loading = loungeOpening,
                                modifier = Modifier.testTag(AgentLoungeTestTags.ProfileAction)
                            ) {
                                RaftContentLucideIcon(AgentLoungeIcon, size = RaftTheme.controls.barIconSize)
                            }
                        }
                        if (showMessage && membersHeaderMessageUsesIconOnly(member.kind)) {
                            RaftIconButton(
                                onClick = onOpenDirectMessage,
                                tooltip = stringResource(Res.string.member_label_message),
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Lg,
                                loading = directMessageOpening,
                                modifier = Modifier.testTag("agent-profile-message"),
                            ) {
                                // raft-ui `DirectMessageIcon`, as the web head draws it.
                                RaftContentLucideIcon(RaftLucideIconName.DirectMessage, size = RaftTheme.controls.barIconSize)
                            }
                        } else if (showMessage) {
                            // A filled Button straight in the head ends on the content edge (raft-ui panelHeadEdges).
                            RaftButton(
                                text = stringResource(Res.string.member_label_message),
                                onClick = onOpenDirectMessage,
                                // The filled button ends 10dp from the edge whatever the head's inset
                                // (endInset): 5 + 5 on a phone.
                                modifier = Modifier.padding(end = (10.dp - RaftBackButtonDefaults.EdgeInset).coerceAtLeast(0.dp)),
                                loading = directMessageOpening,
                                leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.DirectMessage) }
                            )
                        }
                        // The More menu holds runtime controls (for managers) and Pause assistant
                        // (for server owners/admins viewing another member's active assistant).
                        if (hasMore) {
                            RaftIconButton(
                                onClick = {
                                    onRequestManagementMenu(
                                        threeDotButtonAnchorResolver.resolve()
                                    )
                                },
                                tooltip = stringResource(Res.string.tab_more),
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Lg,
                                modifier =
                                    Modifier.testTag("agent-profile-overflow-trigger").raftCaptureLiveRootAnchor(threeDotButtonAnchor) {
                                        currentOnManagementMenuAnchorResolverReady(threeDotButtonAnchorResolver)
                                    }
                            ) {
                                // Web AgentProfileOverflowMenu: EllipsisVertical.
                                RaftContentLucideIcon(RaftLucideIconName.EllipsisVertical, size = RaftTheme.controls.barIconSize)
                            }
                        }
                        // web AgentDetailPanel: the side pane's Close ends the head (nothing outside one).
                        RaftSidePaneCloseButton()
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineSeam))
    }
}

/**
 * Pure builder for [MembersDetailHeader]'s iOS native navigation bar actions:
 * - Preserves `enabled` state (`!directMessageOpening`, `!loungeOpening`).
 * - Prevents `⋯`-inside-`⋯` nested overflow (and duplicate `⋯` buttons) when 3+ actions exist:
 *   keeps the primary reach action (`Message`, else first available) on the bar and folds secondary
 *   reach actions plus a non-ellipsis management entry (`Settings` after a divider) into the native
 *   `⋯` menu. When at most 2 actions exist, both stay on the bar with no synthesized overflow `⋯`.
 */
internal fun membersDetailNativeNavBarActions(
    callLabel: String,
    onStartCall: (() -> Unit)?,
    loungeLabel: String,
    onOpenLounge: (() -> Unit)?,
    loungeOpening: Boolean,
    messageLabel: String,
    onOpenDirectMessage: (() -> Unit)?,
    directMessageOpening: Boolean,
    moreLabel: String,
    manageLabel: String,
    onRequestManagementMenu: (() -> Unit)?,
): List<RaftNativeNavBarAction> {
    val reachActions =
        buildList {
            if (onStartCall != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "member-call",
                        label = callLabel,
                        systemSymbol = "phone",
                        onClick = onStartCall,
                        icon = RaftLucideIconName.Phone,
                    )
                )
            }
            if (onOpenLounge != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "member-lounge",
                        label = loungeLabel,
                        systemSymbol = AgentLoungeSystemSymbol,
                        onClick = onOpenLounge,
                        enabled = !loungeOpening,
                        icon = AgentLoungeIcon,
                    )
                )
            }
            if (onOpenDirectMessage != null) {
                add(
                    RaftNativeNavBarAction(
                        id = "member-message",
                        label = messageLabel,
                        systemSymbol = "message",
                        onClick = onOpenDirectMessage,
                        enabled = !directMessageOpening,
                        priority = Int.MAX_VALUE,
                        icon = RaftLucideIconName.DirectMessage,
                    )
                )
            }
        }
    if (onRequestManagementMenu == null) return reachActions
    // At most 1 reach action + Manage => 2 trailing buttons total, no native overflow ⋯ synthesized.
    if (reachActions.size <= 1) {
        return reachActions +
            RaftNativeNavBarAction(
                id = "member-manage",
                label = moreLabel,
                systemSymbol = "ellipsis",
                onClick = onRequestManagementMenu,
                icon = RaftLucideIconName.EllipsisVertical,
            )
    }
    // 2+ reach actions + Manage => promote primary action (Message if present, else first) to Trailing
    // and fold the remaining reach actions + Manage (styled as Settings after a divider) into native ⋯
    // so UIKit never renders a `⋯` row inside `⋯` or two `⋯` buttons side-by-side.
    val primaryId = if (onOpenDirectMessage != null) "member-message" else reachActions.first().id
    val foldedReach =
        reachActions.map { action ->
            if (action.id == primaryId) {
                action.copy(placement = RaftNativeNavBarPlacement.Trailing, priority = Int.MAX_VALUE)
            } else {
                action.copy(placement = RaftNativeNavBarPlacement.Overflow, priority = 0)
            }
        }
    val hasOverflowReach = foldedReach.any { it.placement == RaftNativeNavBarPlacement.Overflow }
    return foldedReach +
        RaftNativeNavBarAction(
            id = "member-manage",
            label = manageLabel,
            systemSymbol = "gearshape",
            onClick = onRequestManagementMenu,
            placement = RaftNativeNavBarPlacement.Overflow,
            icon = RaftLucideIconName.Settings,
            dividerBefore = hasOverflowReach,
        )
}

/**
 * raft-ui Avatar (the square sticker, [RaftAvatarSize.Xl] with the hard sticker shadow)
 * around the member's resolved avatar (pixel avatar, photo or the app's fallback face).
 */
@Composable
internal fun MembersRaftAvatar(
    member: MemberProfile,
    size: RaftAvatarSize,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    presence: RaftPresence? = null,
    modifier: Modifier = Modifier,
    hardShadow: Boolean = size == RaftAvatarSize.Xl,
) {
    val resolvedAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value)
    val fallbackAvatarWireValue = remember(member.avatar, member.gravatarHash, member.kind, member.id) {
        member.avatarWireValueForAvatarSlot()
    }
    RaftAppAvatarSticker(
        kind = raftAvatarKind(member.kind),
        avatarWireValue = resolvedAvatarWireValue ?: fallbackAvatarWireValue,
        label = member.raftAvatarName(),
        size = size,
        modifier = modifier,
        presence = presence,
        cacheSubject = member.raftAvatarCacheSubject(),
        cacheServerId = member.serverId?.value,
        hardShadow = hardShadow,
    )
}

/**
 * task #515 — web `AgentArchiveDialog` gate `hasComputerWorkspace`
 * (`Boolean(agent.machineId) && agent.external !== true && !isExternalAgentRuntime(runtime)`):
 * the workspace keep/delete choice is offered only when a managed agent really
 * has a workspace on a Computer. External runtimes never do (server would 409
 * `archive_workspace_unavailable`), and a missing machineId hides the radio
 * entirely — the request then archives with the workspace kept.
 */
internal fun membersAgentArchiveHasComputerWorkspace(
    machineId: String?,
    isExternalAgent: Boolean
): Boolean = !isExternalAgent && machineId?.isNotBlank() == true

/**
 * Wire body for `DELETE /agents/:id` — web always sends `{"workspace":...}`.
 */
internal fun membersAgentArchiveRequestBody(choice: AgentArchiveWorkspaceChoice): String =
    choice.toRequestBody()

// Mirrors React ConfirmDialog usage in AgentDetailPanel: message is user-facing
// copy, warning banner shows the message only (never repeats the title), and
// the confirm button carries the action verb (Stop / Archive, #148) with
// warning/destructive color.
@Composable
internal fun membersLifecycleConfirmTitle(action: MembersAgentLifecycleAction, agentName: String): String =
    when (action) {
        MembersAgentLifecycleAction.Stop -> stringResource(Res.string.member_action_stop_agent)
        // task #515: the archive dialog's title carries the agent name, matching
        // web `agent.archive.title` ("Archive {name}?"); other actions keep the
        // action-label title.
        MembersAgentLifecycleAction.Delete ->
            stringResource(Res.string.member_archive_title).replace("%1\$s", agentName)
        else -> action.localizedLabel()
    }

@Composable
private fun membersLifecycleConfirmMessage(action: MembersAgentLifecycleAction, agentName: String): String =
    when (action) {
        MembersAgentLifecycleAction.Stop ->
            stringResource(Res.string.member_dialog_confirm_stop).replace("%1\$s", agentName)
        MembersAgentLifecycleAction.Delete ->
            stringResource(Res.string.member_archive_description)
        MembersAgentLifecycleAction.UnassignMachine ->
            stringResource(Res.string.member_dialog_confirm_unassign).replace("%1\$s", agentName)
        else -> "Are you sure you want to ${action.localizedLabel().lowercase()} \"$agentName\"?"
    }

@Composable
internal fun MembersLifecycleConfirmation(
    action: MembersAgentLifecycleAction,
    agentName: String,
    busy: Boolean,
    archiveHasComputerWorkspace: Boolean = false,
    archiveComputerName: String = "",
    archiveWorkspaceChoice: AgentArchiveWorkspaceChoice = AgentArchiveWorkspaceChoice.Keep,
    onArchiveWorkspaceChoiceChange: (AgentArchiveWorkspaceChoice) -> Unit = {},
    archiveBlockedByMove: Boolean = false,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    // Web `AgentArchiveDialog`: confirm button is warning when the workspace is
    // kept, danger once the user picks "delete the workspace". For non-archive
    // actions the classic destructive flag rules unchanged.
    val isArchive = action == MembersAgentLifecycleAction.Delete
    // Archive overrides the enum's blanket `destructive=true`: web keeps the
    // confirm button at warning until the user picks "delete the workspace".
    val destructive =
        if (isArchive) archiveWorkspaceChoice == AgentArchiveWorkspaceChoice.Delete else action.destructive
    // Hosted inside RaftUnifiedDialog, which owns the card padding.
    // Banner metrics mirror React Banner density=md: p-3 (12), gap-3 (12),
    // text-sm (14/20), border-2, and ConfirmDialog's mb-5 (20) to the buttons.
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        if (isArchive) {
            // Web order: description → workspace question + radio rows → the
            // destructive banner ONLY when "delete" is selected (the keep path
            // carries no warning at all).
            Text(
                text = stringResource(Res.string.member_archive_description),
                // Web ConfirmDialog DialogBody: text-subhead (15/20 400).
                style = RaftType.Subhead,
                color = RaftColor.TextBlack
            )
            if (archiveHasComputerWorkspace) {
                Text(
                    text = stringResource(Res.string.member_archive_workspace_question),
                    style = RaftType.Caption.copy(fontSize = 14.sp, lineHeight = 20.sp),
                    color = RaftColor.TextMutedGray
                )
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    MembersArchiveWorkspaceOption(
                        label = stringResource(Res.string.member_archive_option_keep),
                        description = stringResource(Res.string.member_archive_option_keep_desc)
                            .replace("%1\$s", archiveComputerName),
                        selected = archiveWorkspaceChoice == AgentArchiveWorkspaceChoice.Keep,
                        enabled = !busy,
                        onSelect = { onArchiveWorkspaceChoiceChange(AgentArchiveWorkspaceChoice.Keep) }
                    )
                    MembersArchiveWorkspaceOption(
                        label = stringResource(Res.string.member_archive_option_delete),
                        description = stringResource(Res.string.member_archive_option_delete_desc)
                            .replace("%1\$s", archiveComputerName),
                        selected = archiveWorkspaceChoice == AgentArchiveWorkspaceChoice.Delete,
                        enabled = !busy,
                        onSelect = { onArchiveWorkspaceChoiceChange(AgentArchiveWorkspaceChoice.Delete) }
                    )
                }
            }
            if (archiveWorkspaceChoice == AgentArchiveWorkspaceChoice.Delete && archiveHasComputerWorkspace) {
                MembersLifecycleWarningBanner(
                    destructive = true,
                    text = stringResource(Res.string.member_archive_delete_warning)
                )
            }
            if (archiveBlockedByMove) {
                MembersLifecycleWarningBanner(
                    destructive = false,
                    text = stringResource(Res.string.member_archive_error_migration_active),
                    modifier = Modifier.testTag("agent-archive-moving-guard"),
                )
            }
        } else {
            MembersLifecycleWarningBanner(
                destructive = destructive,
                text = membersLifecycleConfirmMessage(action, agentName)
            )
        }
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                enabled = !busy,
                onClick = onCancel,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg
            )
            RaftButton(
                // #148: the confirm button says the verb only; the title names the agent.
                text = when {
                    isArchive -> stringResource(Res.string.member_archive_confirm)
                    action == MembersAgentLifecycleAction.Stop -> stringResource(Res.string.member_action_stop_confirm)
                    else -> membersLifecycleConfirmTitle(action, agentName)
                },
                loading = busy,
                enabled = !busy && !(isArchive && archiveBlockedByMove),
                // Web ConfirmDialog: confirmVariant danger for what cannot be undone, warning otherwise.
                variant = if (destructive) RaftButtonVariant.Danger else RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                // Web ConfirmDialog carries confirmIcon=<Archive> on the archive
                // confirm; other actions stay icon-less.
                leadingIcon = if (isArchive) {
                    { RaftSlotIcon(RaftLucideIconName.Archive) }
                } else {
                    null
                },
                modifier = Modifier.testTag("agent-lifecycle-confirm"),
                onClick = onConfirm
            )
        }
    }
}


/** Banner row extracted so the archive flow can show it conditionally (web renders it only for the delete choice). */
@Composable
private fun MembersLifecycleWarningBanner(
    destructive: Boolean,
    text: String,
    modifier: Modifier = Modifier,
) {
    RaftBanner(
        description = text,
        status = if (destructive) RaftBannerStatus.Destructive else RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        modifier = modifier.fillMaxWidth(),
    )
}

// ── task #517: post-archive workspace section (web AgentArchiveSection parity) ──

/** Server-bound callbacks for the archive section so page wiring stays flat. */
internal class MembersAgentArchiveInputs(
    /** `GET /agents/:id/archive` — `Content(null)` means no archive record. */
    val loadArchive: suspend (MemberId) -> DataResult<build.raft.app.data.RaftAgentArchive?> = {
        DataResult.Error(ScreenError(code = "archive_unavailable", retryable = false))
    },
    /** `POST /agents/:id/archive/workspace {"action":"delete"}` — returns the updated view. */
    val deleteWorkspace: suspend (MemberId) -> DataResult<build.raft.app.data.RaftAgentArchive> = {
        DataResult.Error(ScreenError(code = "archive_unavailable", retryable = false))
    },
    /** Resolves `archivedByUserId` to a display name; null = render the date alone. */
    val memberNameByUserId: (String) -> String? = { null },
    /** `agent_server_move_v0` enabled on this server: read `GET /agents/:id/server-move` for "Moved to". */
    val serverMoveEnabled: Boolean = false,
    /** `GET /agents/:id/server-move` for archived agents (web `AgentArchiveSection.tsx`). */
    val loadServerMove: (suspend (MemberId) -> DataResult<AgentServerMoveView?>)? = null,
    /** Opens the moved agent in its destination server when `move.to != null`. */
    val onOpenMovedAgent: ((AgentServerMoveDestinationView) -> Unit)? = null,
    /** Optional manage-right override for callers whose live `canManage` excludes archived agents. */
    val canManageOverride: Boolean? = null,
)

internal sealed interface MembersAgentArchiveUiState {
    data object Loading : MembersAgentArchiveUiState
    data class Loaded(val archive: build.raft.app.data.RaftAgentArchive?) : MembersAgentArchiveUiState
    data object Failed : MembersAgentArchiveUiState
}

/** Maps the archive view's `lastErrorCode` to a user-readable line
 *  (web `archiveErrorMessageId` + pending-op overlays). */
@Composable
private fun membersArchiveLastErrorText(
    archive: build.raft.app.data.RaftAgentArchive,
    computer: String
): String? {
    val code = archive.lastErrorCode ?: return null
    return if (archive.pendingOp == null) {
        when (code) {
            "ARCHIVE_WORKSPACE_MISSING" ->
                stringResource(Res.string.member_archive_error_workspace_missing)
            "ARCHIVE_DELETE_UNCONFIRMED" ->
                stringResource(Res.string.member_archive_error_delete_unconfirmed)
            else -> stringResource(Res.string.member_archive_error_generic)
        }
    } else if (code == "ARCHIVE_DELETE_TIMED_OUT") {
        stringResource(Res.string.member_archive_still_deleting, computer)
    } else {
        stringResource(Res.string.member_archive_retrying)
    }
}

/** Maps a refused workspace-delete `ScreenError` to text: known machine codes
 *  get localized copy, everything else shows the raw server message or the
 *  generic failure line (web `archiveRequestErrorMessage`). */
@Composable
private fun membersArchiveDeleteErrorText(error: ScreenError): String =
    when {
        error.serverCode == "archive_migration_active" || error.code == "archive_migration_active" ->
            stringResource(Res.string.member_archive_error_migration_active)
        else -> error.serverMessage?.takeIf { it.isNotBlank() }
            ?: stringResource(Res.string.member_archive_error_generic)
    }

@Composable
internal fun MembersAgentArchiveSection(
    agentId: MemberId,
    canManage: Boolean,
    fallbackArchivedAt: String?,
    timeContext: RaftTimeContext,
    inputs: MembersAgentArchiveInputs
) {
    var archiveState by remember(agentId) {
        mutableStateOf<MembersAgentArchiveUiState>(MembersAgentArchiveUiState.Loading)
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<ScreenError?>(null) }
    var serverMove by remember(agentId) { mutableStateOf<AgentServerMoveView?>(null) }

    LaunchedEffect(agentId) {
        archiveState = when (val result = inputs.loadArchive(agentId)) {
            is DataResult.Content -> MembersAgentArchiveUiState.Loaded(result.data)
            else -> MembersAgentArchiveUiState.Failed
        }
    }

    val effectiveCanManage = inputs.canManageOverride ?: canManage
    LaunchedEffect(agentId, effectiveCanManage, inputs.serverMoveEnabled, inputs.loadServerMove) {
        if (!effectiveCanManage || !inputs.serverMoveEnabled || inputs.loadServerMove == null) {
            serverMove = null
            return@LaunchedEffect
        }
        val result = runCatching { inputs.loadServerMove.invoke(agentId) }.getOrNull()
        if (result is DataResult.Content) {
            serverMove = result.data
        }
    }

    val archive = (archiveState as? MembersAgentArchiveUiState.Loaded)?.archive
    val computer = archive?.machineName?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.member_archive_unknown_computer)
    val workspaceText = when {
        archive == null -> stringResource(Res.string.member_archive_workspace_unknown)
        archive.pendingOp != null ->
            stringResource(Res.string.member_archive_workspace_deleting, computer)
        archive.workspaceState == build.raft.app.data.AgentArchiveWorkspaceState.OnComputer ->
            stringResource(Res.string.member_archive_workspace_on_computer, computer)
        archive.workspaceState == build.raft.app.data.AgentArchiveWorkspaceState.Deleted ->
            stringResource(Res.string.member_archive_workspace_deleted)
        else -> stringResource(Res.string.member_archive_workspace_unknown)
    }
    val archivedAtIso = archive?.archivedAt ?: fallbackArchivedAt
    val archivedAtText = archivedAtIso?.let {
        timeContext.formatTimestampLabel(it).ifBlank { it }
    }
    val archivedByName = archive?.archivedByUserId?.let(inputs.memberNameByUserId)
    val canDeleteWorkspace = effectiveCanManage && archive != null && archive.pendingOp == null &&
        archive.workspaceState == build.raft.app.data.AgentArchiveWorkspaceState.OnComputer &&
        !isActiveServerMove(serverMove) && !deleting

    val completedMove = serverMove?.takeIf { it.state == AgentServerMoveState.Completed }

    MembersDetailSection(
        title = stringResource(Res.string.member_archive_section_title)
    ) {
        if (archiveState == MembersAgentArchiveUiState.Failed) {
            MembersLifecycleWarningBanner(
                destructive = false,
                text = stringResource(Res.string.member_archive_load_failed)
            )
        }
        if (archiveState == MembersAgentArchiveUiState.Failed || archive == null) {
            // Fallback: the same block the pre-archive detail rendered.
            MembersDetailField(
                stringResource(Res.string.member_label_status),
                stringResource(Res.string.member_status_deleted)
            )
            MembersDetailField(
                stringResource(Res.string.member_label_deleted_at),
                archivedAtIso.orDash()
            )
            if (completedMove != null) {
                MembersArchiveMovedToRow(completedMove, inputs.onOpenMovedAgent)
            }
        } else {
            val byName = archivedByName
            MembersDetailField(
                stringResource(Res.string.member_archive_archived_at),
                if (byName != null && archivedAtText != null) {
                    stringResource(Res.string.member_archive_archived_at_by, archivedAtText, byName)
                } else {
                    archivedAtText.orDash()
                }
            )
            if (completedMove != null) {
                MembersArchiveMovedToRow(completedMove, inputs.onOpenMovedAgent)
            }
            MembersDetailField(stringResource(Res.string.member_archive_workspace_label), workspaceText)
            if (archive.waitingForComputer) {
                Text(
                    text = stringResource(Res.string.member_archive_waiting_for_computer, computer),
                    style = RaftType.Caption,
                    color = RaftColor.TextMutedGray
                )
            }
        }
        val lastErrorText = archive?.let { membersArchiveLastErrorText(it, computer) }
        if (lastErrorText != null) {
            MembersLifecycleWarningBanner(destructive = false, text = lastErrorText)
        }
        val requestError = deleteError
        if (requestError != null) {
            MembersLifecycleWarningBanner(
                destructive = false,
                text = membersArchiveDeleteErrorText(requestError)
            )
        }
        if (canDeleteWorkspace) {
            RaftButton(
                text = stringResource(Res.string.member_archive_action_delete_workspace),
                onClick = { confirmDelete = true },
                enabled = !deleting,
                modifier = Modifier.fillMaxWidth(),
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md
            )
        }
    }

    // Drive the suspend delete off the dialog's sync confirm click: the
    // dialog only owns the click, the section owns the request.
    LaunchedEffect(deleting) {
        if (!deleting) return@LaunchedEffect
        when (val result = inputs.deleteWorkspace(agentId)) {
            is DataResult.Content -> {
                archiveState = MembersAgentArchiveUiState.Loaded(result.data)
                confirmDelete = false
            }
            is DataResult.Error -> {
                deleteError = result.error
                confirmDelete = false
            }
            else -> {
                deleteError = ScreenError(code = "agent_archive_workspace_delete_contract_mismatch", retryable = true)
                confirmDelete = false
            }
        }
        deleting = false
    }

    if (confirmDelete) {
        // Web `ConfirmDialog`: action-label title, one message line, cancel +
        // danger confirm (the irreversible red lives here, not on the trigger).
        RaftUnifiedDialog(
            title = stringResource(Res.string.member_archive_delete_workspace_confirm_title),
            dismissEnabled = !deleting,
            dismissOnOutsideTap = false,
            contentPadding = 24.dp,
            onDismiss = { confirmDelete = false }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(
                    text = stringResource(Res.string.member_archive_confirm_delete_workspace, computer),
                    // Web ConfirmDialog danger: the message sits in a Banner, text-callout (14/20 400).
                    style = RaftType.Callout,
                    color = RaftColor.TextBlack
                )
                RaftDialogFooter {
                    RaftButton(
                        text = stringResource(Res.string.common_cancel),
                        enabled = !deleting,
                        onClick = { confirmDelete = false },
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Lg
                    )
                    RaftButton(
                        text = stringResource(Res.string.member_archive_delete_workspace_confirm),
                        loading = deleting,
                        variant = RaftButtonVariant.Danger,
                        size = RaftButtonSize.Lg,
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Trash2) },
                        onClick = {
                            deleting = true
                            deleteError = null
                        }
                    )
                }
            }
        }
    }
}

/**
 * Shows the destination server row inside [MembersAgentArchiveSection] when an
 * archived agent was archived by a completed server move (web `AgentArchiveSection.tsx`).
 */
@Composable
private fun MembersArchiveMovedToRow(
    move: AgentServerMoveView,
    onOpenMovedAgent: ((AgentServerMoveDestinationView) -> Unit)?,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val destination = move.to
    val label = stringResource(Res.string.agent_server_move_moved_to)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 24.dp)
            .testTag(AgentServerMoveTestTags.ArchiveMovedTo),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = label,
            style = typography.caption,
            color = colors.foregroundMuted,
        )
        if (destination != null && onOpenMovedAgent != null) {
            RaftTextLink(
                text = destination.server.name.ifBlank {
                    stringResource(Res.string.agent_server_move_another_server)
                },
                onClick = { onOpenMovedAgent(destination) },
                modifier = Modifier.testTag(AgentServerMoveTestTags.ArchiveMovedToLink),
            )
        } else {
            RaftText(
                text = destination?.server?.name?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.agent_server_move_another_server),
                style = typography.callout.copy(fontWeight = FontWeight.Medium),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * One workspace-disposition row of the archive dialog — web renders a
 * `RadioGroupItem` + 15px/600 label + 13px muted description; the closest
 * shared primitive is the circle `RaftCheckMarker` used by
 * `RaftUiRadioRow`, with the whole row tappable.
 */
@Composable
private fun MembersArchiveWorkspaceOption(
    label: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.raftClickable(onClick = onSelect, role = Role.RadioButton, tier = RaftHoverTier.Subtle) else Modifier)
            .semantics { this.selected = selected }
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        RaftCheckMarker(
            checked = selected,
            shape = RaftCheckMarkerShape.Circle,
            tone = RaftCheckMarkerTone.YellowFill,
            disabled = !enabled,
            size = 16.dp,
            modifier = Modifier.padding(top = 2.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = RaftType.Subhead.withRaftFontWeight(FontWeight.SemiBold),
                color = if (enabled) RaftColor.TextBlack else RaftColor.TextBlack.copy(alpha = 0.45f)
            )
            Text(
                text = description,
                // Web AgentArchiveDialog: text-footnote font-normal (13/18 400).
                style = RaftType.Footnote,
                color = RaftColor.TextMutedGray
            )
        }
    }
}


@Composable
internal fun MembersRestartResetDialog(
    agentName: String,
    selectedAction: MembersAgentLifecycleAction,
    busy: Boolean,
    errorMessage: String?,
    onSelectedActionChange: (MembersAgentLifecycleAction) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    RaftUnifiedDialog(
        title = stringResource(Res.string.member_dialog_restart_title).replace("%1\$s", agentName),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
        dismissOnOutsideTap = false,
        maxWidth = 520.dp,
        // Web ResetAgentDialog is a ConfirmDialog: 18px title, text-sm option
        // labels, text-xs descriptions. Match the sibling lifecycle confirm dialog.
        titleMaxLines = 2,
        contentSpacing = RaftAppSpacing.Md
    ) {
        // Web ResetAgentDialog: a raft-ui RadioGroup of plain rows (no option cards, no
        // tint or offset shadow on the pick), a destructive Banner under the full reset,
        // and the confirm colour stating the consequence (warning restarts, danger wipes).
        val options =
            listOf(
                MembersAgentLifecycleAction.Restart,
                MembersAgentLifecycleAction.ResetSession,
                MembersAgentLifecycleAction.ResetFull
            )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
        ) {
            errorMessage?.takeIf { it.isNotBlank() }?.let {
                item {
                    RaftBanner(
                        description = stringResource(Res.string.member_error_reset_agent),
                        status = RaftBannerStatus.Destructive,
                        size = RaftBannerSize.Sm
                    )
                }
            }
            item {
                RaftRadioGroup {
                    options.forEach { action ->
                        RaftRadioRow(
                            label = action.restartResetTitle(),
                            description = action.restartResetDescription(),
                            selected = selectedAction == action,
                            enabled = !busy,
                            onClick = { onSelectedActionChange(action) }
                        )
                    }
                }
            }
            if (selectedAction == MembersAgentLifecycleAction.ResetFull) {
                item {
                    RaftBanner(
                        description = stringResource(Res.string.member_dialog_full_reset_warning),
                        status = RaftBannerStatus.Destructive,
                        size = RaftBannerSize.Sm
                    )
                }
            }
        }
        // Same footer as the app's other confirm dialogs (and web ConfirmDialog):
        // right-aligned buttons at their natural width.
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !busy
            )
            RaftButton(
                text = selectedAction.restartResetButtonLabel(),
                onClick = onConfirm,
                variant = selectedAction.restartResetConfirmVariant(),
                size = RaftButtonSize.Lg,
                loading = busy,
                loadingLabel = stringResource(Res.string.member_action_restarting),
                leadingIcon = {
                    RaftLucideIcon(
                        RaftLucideIconName.RotateCcw,
                        modifier = Modifier.size(16.dp),
                        color = raftArgbHex(LocalRaftContentColor.current)
                    )
                }
            )
        }
    }
}


/**
 * Web `AgentDetailPanel` / `ConfirmDialog` (`variant="warning"`): confirms pausing another
 * member's personal assistant. Errors stay inside the dialog so the admin can retry or cancel.
 */
@Composable
internal fun MembersPauseAssistantDialog(
    agentName: String,
    busy: Boolean,
    errorMessage: String?,
    errorTraceId: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftUnifiedDialog(
        title = stringResource(Res.string.assistant_pause_confirm_title, agentName),
        dismissEnabled = !busy,
        dismissOnOutsideTap = false,
        maxWidth = 384.dp,
        contentPadding = 24.dp,
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            ) {
                MembersLifecycleWarningBanner(
                    destructive = false,
                    text = stringResource(Res.string.assistant_pause_confirm_body),
                )
                errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RaftBanner(
                            description = message,
                            status = RaftBannerStatus.Destructive,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.testTag("assistant-pause-error"),
                        )
                        RaftTraceIdNote(errorTraceId)
                    }
                }
            }
            RaftDialogFooter {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !busy,
                )
                RaftButton(
                    text = stringResource(Res.string.assistant_pause_confirm),
                    onClick = onConfirm,
                    modifier = Modifier.testTag("assistant-pause-confirm"),
                    variant = RaftButtonVariant.Warning,
                    size = RaftButtonSize.Lg,
                    loading = busy,
                    loadingLabel = stringResource(Res.string.assistant_pause_pausing),
                )
            }
        }
    }
}


internal fun MembersAgentLifecycleAction.isRestartResetDialogAction(): Boolean =
    this == MembersAgentLifecycleAction.Restart ||
        this == MembersAgentLifecycleAction.ResetSession ||
        this == MembersAgentLifecycleAction.ResetFull

@Composable
private fun MembersAgentLifecycleAction.restartResetTitle(): String =
    when (this) {
        MembersAgentLifecycleAction.Restart -> stringResource(Res.string.member_action_restart_agent)
        MembersAgentLifecycleAction.ResetSession -> stringResource(Res.string.member_action_restart_session)
        MembersAgentLifecycleAction.ResetFull -> stringResource(Res.string.member_action_full_reset_restart)
        else -> localizedLabel()
    }

@Composable
private fun MembersAgentLifecycleAction.restartResetButtonLabel(): String =
    when (this) {
        MembersAgentLifecycleAction.Restart -> stringResource(Res.string.member_action_restart_confirm)
        MembersAgentLifecycleAction.ResetSession -> stringResource(Res.string.member_action_restart_session)
        MembersAgentLifecycleAction.ResetFull -> stringResource(Res.string.member_action_full_reset_restart)
        else -> localizedLabel()
    }

@Composable
private fun MembersAgentLifecycleAction.restartResetDescription(): String =
    when (this) {
        MembersAgentLifecycleAction.Restart ->
            stringResource(Res.string.member_dialog_restart_description)
        MembersAgentLifecycleAction.ResetSession ->
            stringResource(Res.string.member_dialog_reset_session_description)
        MembersAgentLifecycleAction.ResetFull ->
            stringResource(Res.string.member_dialog_full_reset_description)
        else -> ""
    }

private fun MembersAgentLifecycleAction.restartResetConfirmVariant(): RaftButtonVariant =
    if (this == MembersAgentLifecycleAction.ResetFull) RaftButtonVariant.Danger else RaftButtonVariant.Warning

/**
 * raft-ui ConversationPanelTabs + TabsList (default variant), as the web agent page: sticker
 * tabs (16dp icon, callout label) 2dp apart on `layer-canvas`, 16 / 8dp padding and a
 * `line-seam` under them ([RaftTabStrip]); the selected tab scrolls itself into view.
 * Long-press drag reorders (raft-ui SortableTabsList): the dragged tab follows the finger,
 * lifted (translucent, `info-soft` fill, drawn above its neighbours) so the drag is visible even
 * on the selected tab, and drops past every neighbour whose midpoint it crosses
 * ([membersAgentTabDropIndex]).
 */
@Composable
internal fun MembersAgentTabBar(
    tabs: List<MembersAgentDetailTab>,
    selectedTab: MembersAgentDetailTab,
    onSelectedTabChange: (MembersAgentDetailTab) -> Unit,
    onReorderTabs: ((List<MembersAgentDetailTab>) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var draggedTab by remember { mutableStateOf<MembersAgentDetailTab?>(null) }
    var dragOffsetX by remember { mutableStateOf(0f) }
    // Keyed by the stable enum, not by `tabs`: a reorder must not drop measured widths, since
    // onSizeChanged does not refire for tabs whose size did not change.
    val tabWidthsPx = remember { mutableStateMapOf<MembersAgentDetailTab, Int>() }
    val currentTabs by rememberUpdatedState(tabs)
    val tabGapPx = with(LocalDensity.current) { 2.dp.toPx() }
    val dragFill = RaftTheme.colors.infoSoft
    RaftTabStrip(modifier = modifier) {
        tabs.forEach { tab ->
            key(tab) {
                val dragging = tab == draggedTab
                RaftTab(
                    text = tab.localizedLabel(),
                    selected = tab == selectedTab,
                    onClick = { onSelectedTabChange(tab) },
                    icon = { RaftContentLucideIcon(tab.iconName) },
                    modifier = Modifier
                        // The web's `panel-tab-<id>` (AGENT_TABS ids; Apps is `integrations`).
                        .testTag("panel-tab-" + if (tab == MembersAgentDetailTab.Apps) "integrations" else tab.name.lowercase())
                        .onSizeChanged { tabWidthsPx[tab] = it.width }
                        .then(
                            if (dragging) {
                                Modifier
                                    .zIndex(1f)
                                    .graphicsLayer {
                                        translationX = dragOffsetX
                                        alpha = 0.85f
                                    }
                                    .background(dragFill, RoundedCornerShape(RaftRadius.Control))
                            } else {
                                Modifier
                            }
                        )
                        .pointerInput(tab, onReorderTabs) {
                            if (onReorderTabs == null) return@pointerInput
                            // raft-ui 0.32.2 (#787): the drag starts after the 500ms touch hold.
                            raftDetectDragGesturesAfterHold(
                                onDragStart = {
                                    draggedTab = tab
                                    dragOffsetX = 0f
                                },
                                onDragEnd = {
                                    val order = currentTabs
                                    val fromIndex = order.indexOf(tab)
                                    val toIndex = membersAgentTabDropIndex(
                                        widthsPx = order.map { tabWidthsPx[it] ?: 0 },
                                        gapPx = tabGapPx,
                                        fromIndex = fromIndex,
                                        dragOffsetPx = dragOffsetX
                                    )
                                    if (fromIndex in order.indices && toIndex != fromIndex) {
                                        onReorderTabs(order.membersMoveTab(fromIndex, toIndex))
                                    }
                                    draggedTab = null
                                    dragOffsetX = 0f
                                },
                                onDragCancel = {
                                    draggedTab = null
                                    dragOffsetX = 0f
                                }
                            ) { change, dragAmount ->
                                change.consume()
                                dragOffsetX += dragAmount.x
                            }
                        }
                )
            }
        }
    }
}


internal data class MembersAgentRuntimeErrorBannerState(
    val errorText: String,
    val showViewLogs: Boolean,
    /** A typed BillingError (botiverse/slock #13435): the billing banner, whose one action is model settings. */
    val billingExhausted: Boolean = false
)

internal fun membersAgentRuntimeErrorBannerState(
    memberKind: MemberKind,
    selectedTab: MembersAgentDetailTab,
    runtimeErrorText: String?,
    billingExhausted: Boolean = false
): MembersAgentRuntimeErrorBannerState? {
    if (memberKind != MemberKind.Agent) return null
    val errorText = runtimeErrorText?.takeIf { it.isNotBlank() } ?: return null
    return MembersAgentRuntimeErrorBannerState(
        errorText = errorText,
        // The billing banner keeps one action (its copy rule); its log is still on the Activity tab.
        showViewLogs = selectedTab != MembersAgentDetailTab.Activity && !billingExhausted,
        billingExhausted = billingExhausted
    )
}

/**
 * A kept BillingError is on screen and the agent is running again (botiverse/slock #13435): the
 * error may have been cleared without this page hearing `agent:updated`, so re-read once.
 */
internal fun membersBillingErrorRereadDue(billingErrorShown: Boolean, liveStatus: AgentStatus?): Boolean =
    billingErrorShown &&
        when (liveStatus) {
            AgentStatus.Online, AgentStatus.Working, AgentStatus.Thinking, AgentStatus.Idle -> true
            AgentStatus.Offline, AgentStatus.Disconnected, AgentStatus.Error, null -> false
        }

/** The runtime editor can open now: the pencil's conditions (a known status, a readable config, the v2 form). */
internal fun membersRuntimeEditorCanOpen(
    canEdit: Boolean,
    hasAuthority: Boolean,
    hasConfig: Boolean,
    runtimeEditorReady: Boolean,
    hasFormV2Access: Boolean
): Boolean = canEdit && hasAuthority && hasConfig && runtimeEditorReady && hasFormV2Access

/** An open-editor request acts only once the editor can open; until then it stays pending. */
internal fun membersRuntimeEditorOpenRequestActs(requested: Boolean, canOpen: Boolean): Boolean = requested && canOpen

/**
 * Web AgentDetailPanel `canOpenModelSettings` (`canManageAgent && !agent.deletedAt &&
 * !isExternalAgent && !activityOnly`; the app has no activity-only page, and [canManage] is
 * already false for an archived agent).
 */
internal fun membersAgentCanOpenModelSettings(canManage: Boolean, isExternalAgent: Boolean): Boolean =
    canManage && !isExternalAgent

@Composable
internal fun MembersAgentDetailStateNotice(
    state: MembersAgentDetailLoadState,
    modifier: Modifier = Modifier
) {
    val errorStrings = localizedErrorPresentationStrings()
    val message =
        when (state) {
            MembersAgentDetailLoadState.Loading -> stringResource(Res.string.member_state_loading_agent_profile)
            MembersAgentDetailLoadState.Empty -> stringResource(Res.string.member_state_agent_profile_unavailable)
            is MembersAgentDetailLoadState.Error ->
                "${stringResource(Res.string.member_error_load_agent_profile)}: ${state.error.userFacingMessage(errorStrings)}"
            is MembersAgentDetailLoadState.NoPermission ->
                "${stringResource(Res.string.member_error_private_surfaces_hidden)}: ${state.blocker.userFacingMessage(errorStrings)}"
            MembersAgentDetailLoadState.Idle -> null
            is MembersAgentDetailLoadState.Content ->
                if (state.refreshing) stringResource(Res.string.member_state_refreshing_agent_profile) else null
        }
    val resolved = message ?: return
    // raft-ui Banner (sm): info while loading, warning when the profile can't be shown.
    val status =
        when (state) {
            MembersAgentDetailLoadState.Loading,
            is MembersAgentDetailLoadState.Content -> RaftBannerStatus.Info
            else -> RaftBannerStatus.Warning
        }
    RaftBanner(
        description = resolved,
        status = status,
        size = RaftBannerSize.Sm,
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
internal fun MembersAgentRuntimeErrorBanner(
    errorText: String,
    canViewPrivate: Boolean,
    showViewLogs: Boolean,
    onViewLogs: () -> Unit,
    onCopyInfo: () -> Unit,
    modifier: Modifier = Modifier,
    /** The agent's name when the error is a typed BillingError: the billing banner (web AgentRuntimeErrorNotice). */
    billingAgentName: String? = null,
    /** Present when the viewer may open the agent's model settings. */
    onOpenModelSettings: (() -> Unit)? = null,
    /**
     * The error has a code (web #13985): [errorText] is the code's catalog sentence, which every
     * viewer reads, and a manager reads the error's detail under it.
     */
    coded: AgentRuntimeErrorDisplay.Coded? = null
) {
    if (billingAgentName != null) {
        MembersAgentBillingBanner(
            title = errorText,
            agentName = billingAgentName,
            onOpenModelSettings = onOpenModelSettings,
            modifier = modifier
        )
        return
    }
    // raft-ui PanelNotice under the header, as web AgentRuntimeErrorNotice: the runtime error in
    // full, then its actions (PanelNoticeActions): on a phone on their own line under the error from
    // where its text starts; on the right of its first line from 480dp, or when Copy is the only one
    // (#proj-mobile:#575). A ghost icon button that copies the diagnostic info (web
    // CopyableCodeAction, `icon-md` with the 16px Copy, turning to a check once copied) and a
    // `text-footnote` View logs TextLink (raft-design "When something fails": a button that copies,
    // and a View logs link).
    RaftPanelNotice(
        message = if (canViewPrivate || coded != null) errorText else stringResource(Res.string.member_state_agent_error),
        modifier = modifier,
        // Web: a manager's detail goes under the code's headline (muted).
        details = listOfNotNull(coded?.detail?.trim()?.takeIf { canViewPrivate && it.isNotEmpty() }),
        status = RaftBannerStatus.Warning,
        // Copy alone (no View logs, as on Activity) stays at the end of the first line.
        iconOnlyActions = !showViewLogs,
        actions = if (canViewPrivate) {
            {
                // Web CopyableCodeAction: a check and "Copied" for a moment after a copy, then back.
                var copied by remember { mutableStateOf(false) }
                LaunchedEffect(copied) {
                    if (copied) {
                        delay(MembersAgentCopyFeedbackMillis)
                        copied = false
                    }
                }
                val copyLabel = stringResource(if (copied) Res.string.common_copied else Res.string.member_action_copy_info)
                RaftIconButton(
                    onClick = {
                        onCopyInfo()
                        copied = true
                    },
                    tooltip = copyLabel,
                    modifier = Modifier.testTag(MembersAgentRuntimeErrorNoticeTestTags.CopyInfo),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md,
                ) {
                    RaftGlyphIcon(if (copied) RaftGlyph.Check else RaftGlyph.Copy, size = 16.dp)
                }
                if (showViewLogs) {
                    RaftTextLink(
                        text = stringResource(Res.string.member_action_view_logs),
                        onClick = onViewLogs,
                        modifier = Modifier.testTag(MembersAgentRuntimeErrorNoticeTestTags.ViewLogs),
                        style = RaftTheme.typography.footnote,
                        maxLines = 1,
                    )
                }
            }
        } else {
            null
        }
    )
}

/** raft-ui `useCopyToClipboard({ timeout: 1400 })` in CopyableCodeRoot. */
private const val MembersAgentCopyFeedbackMillis = 1_400L

internal object MembersAgentRuntimeErrorNoticeTestTags {
    const val CopyInfo = "agent-runtime-error-copy-info"
    const val ViewLogs = "agent-runtime-error-view-logs"
}

internal object MembersAgentBillingBannerTestTags {
    const val Banner = "agent-billing-banner"
    const val ModelSettings = "agent-billing-banner-model-settings"
}

/**
 * Web AgentRuntimeErrorNotice's billing banner (botiverse/slock #13435, #17643): a non-live
 * warning [RaftBanner] inset to the panel's margins and closed by a bottom seam, showing the
 * title, a body naming the agent, and one outline action — View model settings for whoever may
 * open them, otherwise who can fix it. No diagnostic copy button (running out of credit is not
 * a fault to diagnose; its log stays on the Activity tab). Catalog copy, so every viewer gets
 * it, and no dismissal of its own: it goes when the error does.
 */
@Composable
private fun MembersAgentBillingBanner(
    title: String,
    agentName: String,
    onOpenModelSettings: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val seam = RaftTheme.colors.lineSeam
    val body = stringResource(Res.string.agent_runtime_error_billing_exhausted_body, agentName)
    val description =
        if (onOpenModelSettings == null) {
            "$body\n${stringResource(Res.string.agent_runtime_error_billing_exhausted_ask_admin)}"
        } else {
            body
        }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .drawBehind {
                    val w = RaftStroke.Hairline.toPx()
                    drawLine(seam, Offset(0f, size.height - w / 2f), Offset(size.width, size.height - w / 2f), strokeWidth = w)
                }
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        RaftBanner(
            description = AnnotatedString(description),
            status = RaftBannerStatus.Warning,
            modifier = Modifier.fillMaxWidth().testTag(MembersAgentBillingBannerTestTags.Banner),
            title = title,
            live = false,
            action =
                onOpenModelSettings?.let { open ->
                    {
                        RaftButton(
                            text = stringResource(Res.string.agent_runtime_error_billing_exhausted_view_model_settings),
                            onClick = open,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(MembersAgentBillingBannerTestTags.ModelSettings),
                        )
                    }
                },
        )
    }
}
