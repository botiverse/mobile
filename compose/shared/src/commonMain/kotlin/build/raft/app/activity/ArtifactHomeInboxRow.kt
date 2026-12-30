package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityArtifactHomeMetadata
import build.raft.app.data.ActivityGroupedEntry
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMentionMarker
import build.raft.designsystem.components.RaftUnreadCount
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftPointerHoverPosition
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import org.jetbrains.compose.resources.stringResource

internal const val ActivityArtifactHomeRowTag = "inbox-artifact-home-row"

/**
 * Builds a synthetic conversation [InboxItem] representing an `ArtifactHome` row's parent DM or
 * channel so opening the conversation, pinning, muting, and opening the header context menu reuse
 * the exact same conversation pathways as regular rows (web `openArtifactHomeCtxMenu` /
 * `handleOpenHomeConversation`).
 */
internal fun ActivityArtifactHomeMetadata.toSyntheticConversationItem(
    sortAt: String,
): InboxItem {
    val isDm = kind == "dm"
    val cleanLabel = (if (isDm) peerDisplayName ?: label else label).orEmpty().ifBlank { channelId }
    return InboxItem(
        key = if (isDm) "dm:$channelId" else "channel:$channelId",
        kind = if (isDm) InboxItemKind.DirectMessage else InboxItemKind.Channel,
        channelId = ChannelId(channelId),
        channelName = cleanLabel,
        channelKind = if (isDm) ConversationKind.DirectMessage else ConversationKind.Channel,
        unreadCount = 0,
        hasMention = false,
        lastMessageAt = sortAt,
        latestActivityAt = sortAt,
        loungeAgent = if (isDm) null else loungeAgent,
    )
}

/**
 * Header-only DM or channel row brought back by Artifact news (`activity_artifact_tree_v0`,
 * web `ArtifactHomeInboxRow.tsx`, `raft-design#1747`):
 * - Renders the conversation's avatar/tile, title (with Lounge name or App Bot badge), and row
 *   timestamp (`sortAt`) on line 1, with NO old message line.
 * - Renders its `ActivityArtifactTiers` directly below (unguided), with the combined unread count
 *   and `@` mark replacing the newest Artifact line's own timestamp (the title row already shows
 *   that time).
 * - Left-swipe Done marks all grouped Artifacts Done; no right-swipe (matching standalone Artifact
 *   rows).
 */
@Composable
internal fun ActivityArtifactHomeRow(
    entry: ActivityGroupedEntry.ArtifactHome,
    context: ActivityConversationListContext,
    selectedFilter: InboxFilter,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    dmPeerNames: Map<String, String>,
    divider: Boolean,
    selected: Boolean,
    selectedArtifactKey: String?,
    menuOpen: Boolean,
    timeContext: RaftTimeContext?,
    agentStatusResolver: RaftAgentStatusResolver,
    openGestureKey: String,
    captureMenuAnchor: Boolean,
    onOpenHome: () -> Unit,
    onOpenHomeMenu: (RaftPopoverAnchor) -> Unit,
    onOpenArtifact: (InboxItem) -> Unit,
    onOpenArtifactMenu: (InboxItem, RaftPopoverAnchor) -> Unit,
    onDoneArtifacts: () -> Unit,
    swipeOpenSide: ActivitySwipeSide? = null,
    onSwipeOpenChange: (ActivitySwipeSide?) -> Unit = {},
    onSwipeOpenRowPlaced: ((androidx.compose.ui.layout.LayoutCoordinates) -> Unit)? = null,
    swipeStateKey: String = entry.key,
    exiting: Boolean = false,
    onExitCollapsed: () -> Unit = {},
    onInFlightExitDisposed: () -> Unit = {},
    onSwipeDoneStart: (() -> Boolean)? = null,
    layout: ActivityRowLayout = activityRowLayout,
    dated: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val home = entry.home
    val isDm = home.kind == "dm"
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val rowShape = RoundedCornerShape(RaftRadius.Container)
    val hairline = colors.lineHairline
    val titleLine = 22.dp

    val unreadCount = remember(entry.artifacts) { entry.artifacts.sumOf { it.unreadCount.coerceAtLeast(0) } }
    val hasMention = remember(entry.artifacts) { entry.artifacts.any { it.hasMention && it.unreadCount > 0 } }
    val showMentionMarker = selectedFilter != InboxFilter.Mentions && hasMention && unreadCount > 0
    val strong = unreadCount > 0

    val dmPeer = if (isDm) context.dmPeersByChannelId[home.channelId] else null
    val contextLounge = if (!isDm) context.loungesByChannelId[home.channelId] else null
    val loungeModel =
        if (!isDm) {
            val serverLounge = home.loungeAgent
            if (serverLounge != null || contextLounge != null) {
                val resolvedAgentId = serverLounge?.id?.takeIf { it.isNotBlank() } ?: contextLounge?.agentId.orEmpty()
                val resolvedName =
                    serverLounge?.resolveLiveDisplayName { id ->
                        loungeAgentDisplayName(context.liveAgentNamesById[id])
                            ?: loungeAgentDisplayName(senderProfiles[id]?.displayName)
                    }
                        ?: resolvedAgentId.takeIf { it.isNotEmpty() }?.let { id ->
                            loungeAgentDisplayName(context.liveAgentNamesById[id])
                                ?: loungeAgentDisplayName(senderProfiles[id]?.displayName)
                        }
                        ?: contextLounge?.agentName?.let(::loungeAgentDisplayName)
                val resolvedAvatar =
                    resolvedAgentId.takeIf { it.isNotEmpty() }?.let { context.liveAgentAvatarsById[it] }
                        ?: contextLounge?.avatarWireValue
                ActivityConversationLounge(
                    agentId = resolvedAgentId,
                    agentName = resolvedName.orEmpty(),
                    avatarWireValue = resolvedAvatar,
                )
            } else {
                null
            }
        } else {
            null
        }
    val loungeTitle = loungeModel?.let { agentLoungeTitle(it.agentName) }
    val fallbackTitle = stringResource(Res.string.activity_fallback_conversation_update)
    val titleLabel =
        if (isDm) {
            dmPeer?.displayName?.takeIf { it.isNotBlank() }
                ?: dmPeerNames[home.channelId]?.takeIf { it.isNotBlank() }
                ?: home.peerDisplayName?.takeIf { it.isNotBlank() }
                ?: home.label?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: fallbackTitle
        } else {
            loungeTitle
                ?: home.label?.removePrefix("#")?.takeIf { it.isNotBlank() }
                ?: fallbackTitle
        }
    val channelSymbol = if (!isDm) context.channelSymbolsByChannelId[home.channelId] ?: "#" else "#"
    val syntheticItem =
        remember(home, entry.sortAt) {
            home.toSyntheticConversationItem(sortAt = entry.sortAt)
        }
    val leadingModel =
        remember(isDm, dmPeer, loungeModel, channelSymbol, strong, showMentionMarker, unreadCount) {
            ActivityConversationRowModel(
                leadingKind = if (isDm) ActivityConversationLeadingKind.DirectMessage else ActivityConversationLeadingKind.Channel,
                dmPeer = dmPeer,
                title = null,
                threadChannelLabel = null,
                sender = null,
                preview = null,
                muted = false,
                strong = strong,
                showMentionMarker = showMentionMarker,
                unreadCount = unreadCount,
                showUnreadCount = unreadCount > 0,
                hasDraft = false,
                taskNumber = null,
                taskStatus = null,
                channelSymbol = channelSymbol,
                lounge = loungeModel,
            )
        }

    // In a DM header-only row, omit the DM peer's own name on Artifact child lines (Kirby #533).
    val dmPeerSender =
        remember(isDm, dmPeer, home.peerDisplayName, home.label) {
            if (!isDm) {
                null
            } else {
                ArtifactTierParentSender(
                    id = dmPeer?.peerId,
                    name = dmPeer?.displayName ?: home.peerDisplayName ?: home.label?.removePrefix("@"),
                )
            }
        }

    var pressed by remember(entry.key) { mutableStateOf(false) }
    val hoverSource = rememberRaftInteractionSource()
    val hover = rememberRaftStateOverlay(hoverSource, RaftHoverTier.Cell, selected = selected || menuOpen || pressed)
    var pointerHovering by remember(entry.key) { mutableStateOf(false) }
    val doneButton =
        activityRowDoneButton(
            pointerInput = RaftTheme.pointerInput,
            revealed = pointerHovering || selected || menuOpen,
            canMarkDone = true,
            hasAction = true,
        )
    val doneButtonBox = RaftTheme.controls.let { if (it.rowHeight != null) it.barButtonSize else ActivityRowDoneButtonBox }
    val doneRoom = doneButton?.let { doneButtonBox + it.gap } ?: 0.dp
    val openLabel = stringResource(Res.string.common_open)
    val swipeButtons = activitySwipeButtons(doneEnabled = true, endActions = emptyList())

    ActivitySwipeActionsBox(
        gestureKey = openGestureKey,
        stateKey = swipeStateKey,
        buttons = swipeButtons,
        openSide = swipeOpenSide,
        onOpenChange = onSwipeOpenChange,
        onDone = onDoneArtifacts,
        onAction = {},
        startButton = null, // No right-swipe on header-only Artifact rows (matching standalone Artifact rows).
        onToggleRead = {},
        modifier = modifier.fillMaxWidth().testTag(ActivityArtifactHomeRowTag),
        onOpenRowPlaced = onSwipeOpenRowPlaced,
        exiting = exiting,
        onExitCollapsed = onExitCollapsed,
        onBeforeDone = { onSwipeDoneStart?.invoke() ?: true },
        onBeforeExitAction = { false },
        onInFlightExitDisposed = onInFlightExitDisposed,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = layout.shapeInset)
                    .then(
                        when {
                            selected -> Modifier.background(colors.infoSoft, rowShape)
                            menuOpen -> Modifier.background(colors.fillSubtle, rowShape)
                            pressed -> Modifier.background(colors.fillMedium, rowShape)
                            else -> Modifier
                        }
                    )
                    .raftStateOverlay(hover, rowShape)
                    .raftPointerHover(hoverSource)
                    .raftPointerHoverPosition { position -> pointerHovering = position != null }
                    .then(
                        if (divider && layout.dividers) {
                            Modifier.drawBehind {
                                val start = 62.dp.toPx()
                                drawLine(hairline, Offset(start, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
                            }
                        } else {
                            Modifier
                        }
                    )
                    .raftSafeAreaHorizontalPadding(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .activityRowGestures(
                            gestureKey = openGestureKey,
                            captureMenuAnchor = captureMenuAnchor,
                            onClick = onOpenHome,
                            onOpenMenu = onOpenHomeMenu,
                            onPressedChange = { down -> pressed = down },
                        )
                        .semantics(mergeDescendants = false) {
                            role = Role.Button
                            onClick(label = openLabel) {
                                onOpenHome()
                                true
                            }
                        }
                        .heightIn(min = layout.minHeight)
                        .padding(
                            start = layout.contentPadX,
                            end = layout.contentPadX + doneRoom,
                            top = layout.padY,
                            bottom = layout.padY,
                        ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                ActivityConversationLeading(
                    model = leadingModel,
                    fallbackLabel = titleLabel,
                    agentStatusResolver = agentStatusResolver,
                    modifier =
                        if (layout.leadingTopPadding > 0.dp) {
                            Modifier.padding(top = layout.leadingTopPadding)
                        } else {
                            Modifier
                        },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.height(titleLine),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftText(
                                text = titleLabel,
                                modifier = Modifier.weight(1f, fill = false),
                                style = typography.subhead.copy(fontWeight = if (strong) FontWeight.Bold else FontWeight.SemiBold),
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val dmAppBotPeerId = dmPeer?.takeIf { isDm && it.peerIsAgent }?.peerId
                            val appBot = rememberRaftMemberAppBot(dmAppBotPeerId)
                            if (appBot != null) {
                                RaftAppBotBadge(identity = appBot, botName = titleLabel)
                            }
                        }
                        ActivityConversationTime(
                            item = syntheticItem,
                            timeContext = timeContext,
                            pointerHovering = pointerHovering,
                            dated = dated,
                            overrideTimeValue = entry.sortAt,
                        )
                    }
                    ActivityArtifactTiers(
                        artifacts = entry.artifacts,
                        allowGuide = false,
                        linkedIds = emptySet(),
                        guideStartsFromReplies = false,
                        parentSender = dmPeerSender,
                        selectedArtifactKey = selectedArtifactKey,
                        senderProfiles = senderProfiles,
                        jointChannelIds = context.jointChannelIds,
                        timeContext = timeContext,
                        dated = dated,
                        rowTime = entry.sortAt,
                        muted = false,
                        captureMenuAnchor = captureMenuAnchor,
                        onOpenArtifact = onOpenArtifact,
                        onOpenArtifactMenu = onOpenArtifactMenu,
                        inlineMarks =
                            if (unreadCount > 0 || showMentionMarker) {
                                {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (showMentionMarker) {
                                            RaftMentionMarker()
                                        }
                                        if (unreadCount > 0) {
                                            RaftUnreadCount(count = unreadCount)
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                    )
                }
            }
            if (doneButton != null) {
                val doneLabel =
                    stringResource(
                        Res.string.activity_row_mark_row_done,
                        if (isDm) "@$titleLabel" else if (loungeTitle != null) loungeTitle else "#$titleLabel",
                    )
                RaftIconButton(
                    onClick = onDoneArtifacts,
                    tooltip = stringResource(Res.string.thread_action_mark_done),
                    contentDescription = doneLabel,
                    variant = doneButton.variant,
                    size = RaftIconButtonSize.Row,
                    hitSize = doneButton.hitSize,
                    modifier =
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = layout.contentPadX)
                            .testTag(ActivityRowDoneTag),
                ) {
                    RaftContentLucideIcon(RaftLucideIconName.Check, size = 18.dp)
                }
            }
        }
    }
}
