package build.raft.app.members.profilev2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftHeaderStackedLines
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPaneAwareBackButton
import build.raft.app.RaftPanelHeadAvatarRing
import build.raft.app.RaftPanelHeadInlineMetaGap
import build.raft.app.RaftSidePaneCloseButton
import build.raft.app.components.RaftSlotIcon
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalRaftMembersWideSplitDetail
import build.raft.app.members.MembersRaftAvatar
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.detailHandle
import build.raft.app.members.raftMembersDetailShowsBack
import build.raft.app.model.MemberProfile
import build.raft.app.resources.*
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.raftSidePaneShowsBack
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMenuItem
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
 * Sticky root header for grouped Agent Profile v2 (slock #19341/#19353/#19358):
 * - Shows avatar, display name, and `@handle` ONLY once the head block has scrolled out of view
 *   ([showIdentity] == true).
 * - Overflow menu `⋯` holds only Lounge (when offered); management actions live in the Actions
 *   group at the end of the page. When there is nothing to hold, no `⋯` is rendered.
 */
@Composable
internal fun AgentProfileV2RootHeader(
    member: MemberProfile,
    deleted: Boolean,
    showIdentity: Boolean,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    onBack: () -> Unit,
    onOpenLounge: (() -> Unit)? = null,
    loungeOpening: Boolean = false,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val topSafeArea = raftTopSafeAreaPadding()
    val showsBack =
        raftMembersDetailShowsBack(
            sidePaneShowsBack = raftSidePaneShowsBack(),
            inWideSplit = LocalRaftMembersWideSplitDetail.current,
        )
    val paneCloses = LocalRaftSidePanePage.current != null
    val startInset = if (showsBack) RaftBackButtonDefaults.EdgeInset else AgentProfileV2HeaderContentMargin
    val endInset = RaftBackButtonDefaults.EdgeInset
    val headerMeta = if (deleted) stringResource(Res.string.member_status_deleted) else member.detailHandle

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
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .raftSafeAreaHorizontalPadding()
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
                if (showIdentity) {
                    Row(
                        modifier = Modifier.weight(1f).testTag("agent-profile-v2-sticky-identity"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                    ) {
                        Box(Modifier.padding(horizontal = RaftPanelHeadAvatarRing)) {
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
                                    modifier = Modifier.alignByBaseline().testTag("agent-profile-v2-sticky-name"),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                RaftText(
                                    text = headerMeta,
                                    modifier = Modifier.weight(1f).alignByBaseline(),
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
                                    modifier = Modifier.testTag("agent-profile-v2-sticky-name"),
                                    style = typography.headline,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onOpenLounge != null) {
                        AgentProfileV2OverflowMenu(
                            onOpenLounge = onOpenLounge,
                            loungeOpening = loungeOpening,
                        )
                    }
                    if (paneCloses) {
                        RaftSidePaneCloseButton()
                    }
                }
            }
        }
        RaftSeparator()
    }
}

/**
 * Web `AgentProfileMenu` (slock #19358): `⋯` holds only Lounge (where applicable);
 * actions on the agent live in the actions group at the end of the page.
 */
@Composable
private fun AgentProfileV2OverflowMenu(
    onOpenLounge: () -> Unit,
    loungeOpening: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val moreLabel = stringResource(Res.string.tab_more)
    val loungeLabel = stringResource(Res.string.agent_lounge_label)
    Box {
        RaftIconButton(
            onClick = { menuOpen = !menuOpen },
            tooltip = moreLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Lg,
            loading = loungeOpening,
            modifier = Modifier.testTag("agent-profile-menu-trigger"),
        ) {
            RaftContentLucideIcon(RaftLucideIconName.EllipsisVertical, size = RaftTheme.controls.barIconSize)
        }
        RaftDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            alignEnd = true,
            modifier = Modifier.testTag("agent-profile-menu"),
        ) {
            RaftMenuItem(
                text = loungeLabel,
                onClick = {
                    menuOpen = false
                    onOpenLounge()
                },
                leadingIcon = { RaftSlotIcon(AgentLoungeIcon) },
                modifier = Modifier.testTag("agent-profile-menu-lounge"),
            )
        }
    }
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
    val paneCloses = LocalRaftSidePanePage.current != null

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
