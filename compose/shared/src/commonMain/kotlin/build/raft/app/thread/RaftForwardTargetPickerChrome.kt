package build.raft.app.thread

import build.raft.designsystem.components.RaftTextFieldClearAction
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.thread.iconName
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import build.raft.app.components.rememberRaftDesignSystemEditor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import build.raft.app.AgentLoungeConversationSide
import build.raft.app.RaftAgentConversationAvatar
import build.raft.app.RaftLoungeAvatar
import build.raft.app.data.ForwardAgentConversationSide
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.RaftAppRadius
import build.raft.app.RaftChannelKindIcon
import build.raft.app.RaftColor
import build.raft.app.RaftHeaderStackedLines
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftContentLucideIcon
import build.raft.app.raftChannelKindGlyph
import build.raft.app.AgentLoungeIcon
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.members.iconName
import build.raft.app.RaftTopPageHeader
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftNativeNavBarDecline
import build.raft.app.rememberChannelDisplay
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.raftArgbHex
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.designsystem.components.RaftBackButton
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckbox
import build.raft.designsystem.components.RaftConversationKindGlyph
import build.raft.designsystem.components.RaftConversationKindIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftComboboxTagFilter
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier

// web ForwardComposerMobile (targets step): a phone PanelHeader whose 44dp ghost Back and
// trailing actions sit 3dp from the screen edges, `main p-3` around the search InputGroup,
// a `mb-1 h-6 px-1` SectionEyebrow, then `stack-y-0.5` ListRows.
private val ForwardPickerHeaderEdgeInset = 3.dp
private val ForwardPickerHeaderContentSpacing = 8.dp
internal val ForwardPickerBodyPadding = 12.dp
private val ForwardPickerEyebrowHeight = 24.dp
private val ForwardPickerRowGap = 2.dp
// FORWARD_TARGET_ROW_CLASS: `min-h-11 gap-3 rounded-control px-2 py-1.5 text-subhead`.
private val ForwardPickerRowMinHeight = 44.dp
private val ForwardPickerRowPaddingHorizontal = 8.dp
private val ForwardPickerRowPaddingVertical = 6.dp
private val ForwardPickerRowGapInner = 12.dp
private val ForwardPickerAvatarSize = 27.dp

@Composable
internal fun RaftForwardPickerHeader(
    subtitle: String,
    multiSelect: Boolean,
    multiSelectAvailable: Boolean,
    dismissEnabled: Boolean,
    onBack: () -> Unit,
    onStartMultiSelect: () -> Unit
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val backLabel =
        if (multiSelect && multiSelectAvailable) stringResource(Res.string.common_cancel) else stringResource(Res.string.common_back)
    // Forward picker is an overlay over the parent conversation with custom Undo/Back, subtitle,
    // and dismissEnabled guards: always decline the host UINavigationBar so toggling multi-select
    // never partially maps onto the parent's bar or lets native Back/swipe pop the conversation.
    RaftNativeNavBarDecline()
    CompositionLocalProvider(LocalRaftNativeNavBar provides null) {
        RaftTopPageHeader(
            title = stringResource(Res.string.thread_forward_select_destinations),
            backgroundColor = RaftColor.Canvas,
            contentStartPadding = ForwardPickerHeaderEdgeInset,
            contentEndPadding = ForwardPickerHeaderEdgeInset,
            contentSpacing = ForwardPickerHeaderContentSpacing,
            titleLeadingContent = {
                if (multiSelect && multiSelectAvailable) {
                    // Leaving multi-select is an undo, not a Back: same 44dp ghost control, Undo2 glyph.
                    RaftIconButton(
                        onClick = onBack,
                        tooltip = backLabel,
                        enabled = dismissEnabled,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Lg
                    ) {
                        ForwardPickerGlyph(RaftLucideIconName.Undo2, RaftBackButtonDefaults.IconSize)
                    }
                } else {
                    RaftBackButton(onClick = onBack, label = backLabel, enabled = dismissEnabled)
                }
            },
            titleContent = {
                RaftHeaderStackedLines(
                    modifier = Modifier.weight(1f),
                    secondary = {
                        RaftText(
                            text = subtitle,
                            style = typography.caption,
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                ) {
                    RaftText(
                        text = stringResource(Res.string.thread_forward_select_destinations),
                        style = typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            trailingContent =
                if (multiSelectAvailable && !multiSelect) {
                    {
                        RaftButton(
                            text = stringResource(Res.string.thread_forward_select_multiple),
                            onClick = onStartMultiSelect,
                            variant = RaftButtonVariant.Ghost
                        )
                    }
                } else {
                    null
                }
        )
    }
}

/**
 * web `InputGroup` + inline-start Search addon (`autoFocus` on the phone picker): the DS
 * field, so focus draws the raft-ui focus ring round the group.
 */
@Composable
internal fun RaftForwardPickerSearchField(
    query: String,
    enabled: Boolean,
    autoFocus: Boolean,
    focusKey: Any?,
    onQueryChange: (String) -> Unit,
    onSearchAction: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val focusRequester = remember { FocusRequester() }
    if (autoFocus) {
        LaunchedEffect(focusKey) {
            // The field may not be attached on the first frame; retry briefly.
            repeat(10) {
                kotlinx.coroutines.delay(50)
                if (runCatching { focusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }
    val searchActions = KeyboardActions(onSearch = { onSearchAction() })
    val searchEditor =
        rememberRaftDesignSystemEditor(
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = searchActions,
            keyboardHeightChange = {},
            focusRequester = focusRequester,
            autoFocus = false,
            onFocus = { onFocusChanged(true) },
            onBlur = { onFocusChanged(false) },
        )
    RaftTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(Res.string.thread_forward_search_targets),
        enabled = enabled,
        leading = { ForwardPickerGlyph(RaftLucideIconName.Search, 18.dp) },
        trailing =
            if (query.isNotEmpty()) {
                { RaftTextFieldClearAction(onClear = { onQueryChange("") }, enabled = enabled) }
            } else {
                null
            },
        keyboardOptions = searchEditor.keyboardOptions,
        keyboardActions = searchEditor.keyboardActions,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = ForwardPickerBodyPadding, top = ForwardPickerBodyPadding, end = ForwardPickerBodyPadding)
                .then(searchEditor.modifier)
    )
}

@Composable
internal fun RaftForwardPickerEyebrow(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = ForwardPickerBodyPadding, end = ForwardPickerBodyPadding, bottom = 4.dp)
                .heightIn(min = ForwardPickerEyebrowHeight)
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftSectionEyebrow(text)
    }
}

internal val ForwardPickerListRowGap: Dp get() = ForwardPickerRowGap

/** web `ForwardComposerTargetList` local-target row: a frameless DS ListRow. */
@Composable
internal fun <T> RaftForwardPickerTargetRow(
    target: RaftForwardTargetPickerItem<T>,
    selected: Boolean,
    showCheckbox: Boolean,
    interactive: Boolean,
    onClick: () -> Unit
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val shape = RoundedCornerShape(RaftAppRadius.Control)
    val agentSide = target.agentSide
    val channelWireType = target.visualKind.channelType()
    val baseLabel = target.forwardPickerLabel()
    val canonicalChannelDisplay =
        if (agentSide == null && channelWireType != null && !target.channelId.isNullOrBlank()) {
            rememberChannelDisplay(
                serverId = target.cacheServerId,
                channelId = target.channelId,
                fallbackName = baseLabel,
                fallbackType = channelWireType,
            )
        } else {
            null
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = ForwardPickerBodyPadding)
                .alpha(if (interactive) 1f else 0.72f)
                .raftClickable(onClick = onClick, shape = shape, tier = RaftHoverTier.Subtle)
                .heightIn(min = ForwardPickerRowMinHeight)
                .padding(horizontal = ForwardPickerRowPaddingHorizontal, vertical = ForwardPickerRowPaddingVertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ForwardPickerRowGapInner)
    ) {
        if (showCheckbox) {
            RaftCheckbox(checked = selected, onCheckedChange = null)
        }
        if (agentSide != null) {
            // An agent's DM or Lounge while the Lounge is available: the agent's face with the
            // corner mark the conversation header uses (lock for the DM, sofa for the Lounge).
            RaftAgentConversationAvatar(
                agentId = target.cacheMemberId,
                avatarWireValue = target.avatarWireValue,
                label = "",
                cacheServerId = target.cacheServerId,
                side =
                    when (agentSide) {
                        ForwardAgentConversationSide.Lounge -> AgentLoungeConversationSide.Lounge
                        ForwardAgentConversationSide.Private -> AgentLoungeConversationSide.Private
                    },
                avatarSize = ForwardPickerAvatarSize,
                modifier = Modifier.testTag(forwardPickerAgentMarkTestTag(agentSide)),
            )
        } else when (target.visualKind) {
            // web AvatarSlot by the peer's kind: without a face an agent wears the robot, a person
            // the placeholder ([RaftMemberAvatar] of the peer's kind), never initials. A recent DM
            // whose peer kind the row does not carry: no letters either (the empty label), the placeholder.
            RaftForwardTargetVisualKind.DirectMessage ->
                RaftMemberAvatar(
                    identity = RaftMemberAvatarIdentity(target.cacheMemberKind, target.cacheMemberId, target.cacheServerId),
                    label = "",
                    avatarSize = ForwardPickerAvatarSize,
                    carriedAvatarWireValue = target.avatarWireValue,
                )
            // web ChannelPicker `ChannelIcon`: the channel's glyph from LocalChannelEntityStore.
            RaftForwardTargetVisualKind.PublicChannel,
            RaftForwardTargetVisualKind.PrivateChannel,
            RaftForwardTargetVisualKind.JointChannel ->
                RaftIconTile(size = RaftIconTileSize.Sm) {
                    val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
                    RaftChannelKindIcon(
                        canonicalChannelDisplay?.kindGlyph(target.serverPublicPageLive)
                            ?: raftChannelKindGlyph(channelWireType),
                        size = RaftIconTileSize.Sm.icon,
                        color = raftArgbHex(ink),
                    )
                }
            RaftForwardTargetVisualKind.Task ->
                RaftIconTile(size = RaftIconTileSize.Sm) {
                    ForwardPickerGlyph(
                        target.visualKind.iconName() ?: RaftLucideIconName.Hash,
                        RaftIconTileSize.Sm.icon
                    )
                }
            // web `<IconTile size="sm"><ThreadMark /></IconTile>`: raft-ui ThreadIcon.
            RaftForwardTargetVisualKind.Thread ->
                RaftIconTile(size = RaftIconTileSize.Sm) {
                    RaftConversationKindIcon(RaftConversationKindGlyph.Thread, size = RaftIconTileSize.Sm.icon)
                }
            // A Lounge row always carries its side (above); never drawn bare.
            RaftForwardTargetVisualKind.AgentLounge ->
                RaftLoungeAvatar(
                    agentId = target.cacheMemberId,
                    avatarWireValue = target.avatarWireValue,
                    label = "",
                    cacheServerId = target.cacheServerId,
                    avatarSize = ForwardPickerAvatarSize,
                )
        }
        // web `ForwardSearchTargetTitle` / `ChannelPicker` `ChannelRowContent`: a DM with an App
        // Bot (an open one, or a new DM to it) shows the Bot badge after the name, 6dp from it.
        val appBot = rememberRaftMemberAppBot(target.forwardAppBotLookupMemberId())
        val rowLabel =
            canonicalChannelDisplay
                ?.takeIf { it.isCanonicalLoaded }
                ?.name
                ?.takeIf { it.isNotBlank() && !isAgentLoungeSlug(it) }
                ?.let { canonicalName -> if (baseLabel.startsWith("#")) "#$canonicalName" else canonicalName }
                ?: baseLabel
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftText(
                text = rowLabel,
                style = typography.subhead.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = appBot == null && !target.current)
            )
            if (appBot != null) RaftAppBotBadge(identity = appBot, botName = target.title)
            // web `ForwardConversationTargetTitle`: the conversation the forward was opened from.
            if (target.current) {
                RaftBadge(
                    text = stringResource(Res.string.thread_forward_current_conversation),
                    appearance = RaftBadgeAppearance.Soft,
                    variant = RaftBadgeVariant.Muted
                )
            }
        }
        // Who will see it, at the row's end: "Direct message" or "Visible to everyone".
        if (agentSide != null) {
            RaftText(
                text =
                    when (agentSide) {
                        ForwardAgentConversationSide.Private -> stringResource(Res.string.thread_forward_target_hint_direct_message)
                        ForwardAgentConversationSide.Lounge -> stringResource(Res.string.thread_forward_target_hint_lounge)
                    },
                style = typography.caption,
                color = colors.foregroundHint,
                maxLines = 1,
            )
        }
    }
}

/** The DM peer whose App Bot identity a forward target shows; null for channels. */
internal fun <T> RaftForwardTargetPickerItem<T>.forwardAppBotLookupMemberId(): String? =
    cacheMemberId?.trim()?.takeIf { visualKind == RaftForwardTargetVisualKind.DirectMessage && it.isNotBlank() }

/**
 * web `targetPickerLabel`: a DM reads `@name`, a channel its bare name. An agent's DM marked with
 * its side reads the bare name (the lock and "Direct message" say it is the DM); a Lounge its title.
 */
internal fun <T> RaftForwardTargetPickerItem<T>.forwardPickerLabel(): String =
    when {
        agentSide != null -> title.removePrefix("@")
        visualKind == RaftForwardTargetVisualKind.DirectMessage && !title.startsWith("@") -> "@$title"
        else -> title
    }

/** Test tag of an agent row's avatar by its side. */
internal fun forwardPickerAgentMarkTestTag(side: ForwardAgentConversationSide): String =
    when (side) {
        ForwardAgentConversationSide.Private -> "forward-target-agent-private"
        ForwardAgentConversationSide.Lounge -> "forward-target-agent-lounge"
    }

@Composable
private fun ForwardPickerGlyph(name: RaftLucideIconName, size: Dp) {
    val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
    RaftLucideIcon(name, modifier = Modifier.size(size), color = raftArgbHex(ink))
}

/** A destination type's name in the filter (web `message.forwardComposer.kind.*`). */
@Composable
internal fun RaftForwardDestinationType.forwardFilterName(): String =
    stringResource(
        when (this) {
            RaftForwardDestinationType.DirectMessage -> Res.string.thread_forward_kind_private
            RaftForwardDestinationType.Channel -> Res.string.thread_forward_kind_channel
            RaftForwardDestinationType.ThreadOrTask -> Res.string.thread_forward_conversations
            RaftForwardDestinationType.Lounge -> Res.string.thread_forward_kind_lounge
        }
    )

/**
 * A type's menu icon: the mark its rows carry (web slock #17932) — the private chat's lock, the
 * channel's # from the one channel glyph chooser, the thread mark, the Lounge's sofa.
 */
@Composable
private fun RaftForwardDestinationType.ForwardFilterIcon() {
    val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
    when (this) {
        RaftForwardDestinationType.DirectMessage -> ForwardPickerGlyph(RaftLucideIconName.Private, 16.dp)
        RaftForwardDestinationType.Channel ->
            RaftChannelKindIcon(
                raftChannelKindGlyph(RaftForwardTargetVisualKind.PublicChannel.channelType()),
                size = 16.dp,
                color = raftArgbHex(ink),
            )
        RaftForwardDestinationType.ThreadOrTask -> RaftConversationKindIcon(RaftConversationKindGlyph.Thread, size = 16.dp, color = ink)
        RaftForwardDestinationType.Lounge -> ForwardPickerGlyph(AgentLoungeIcon, 16.dp)
    }
}

/**
 * The "Destinations" multi-select tag filter under the forward / share picker's search field
 * ([RaftComboboxTagFilter], raft-ui TagFilter, raft-design #1579): unset it is a picker trigger
 * with Activity's ListFilter mark; once types are chosen, they render as removable tags in chosen
 * order, folding overflow into `+N` (`Responsive`) with a clear ×. Opens a bottom sheet on phone
 * and a popover under the filter on wide screens; picking toggles and keeps the list open.
 */
@Composable
internal fun RaftForwardDestinationFilterButton(
    filter: RaftForwardDestinationFilter,
    loungeAvailable: Boolean,
    onFilterChange: (RaftForwardDestinationFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(Res.string.thread_forward_kind_filter)
    val noMatches = stringResource(Res.string.common_no_matches)
    val options =
        forwardDestinationFilterOptions(loungeAvailable).map { type ->
            RaftComboboxOption(
                value = type,
                label = type.forwardFilterName(),
            )
        }
    Row(
        // 12dp under the search field, as the web's phone picker (visual-testing 2026-12-03:
        // components.thread.forward-modal, the filter sat 4dp higher than the web's).
        modifier = modifier.fillMaxWidth().padding(start = ForwardPickerBodyPadding, top = 12.dp, end = ForwardPickerBodyPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftComboboxTagFilter(
            name = name,
            options = options,
            values = filter.selectedTypes(loungeAvailable),
            onValuesChange = { next -> onFilterChange(filter.withTypes(next)) },
            emptyText = { noMatches },
            modifier = Modifier.testTag("forward-kind-filter"),
            // The same filter mark as the other filter buttons (Activity's Filter).
            leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.ListFilter, size = 14.dp) },
            searchPlaceholder = stringResource(Res.string.search_filter_search),
            doneLabel = stringResource(Res.string.common_done),
            clearLabel = stringResource(Res.string.common_clear),
            optionLeading = { option -> option.value.ForwardFilterIcon() },
        )
    }
}

/** Whether [repository] offers the Agent Lounge in [serverId] (flag on, not a Guest); false until known. */
@Composable
internal fun rememberForwardPickerLoungeAvailable(
    repository: build.raft.app.data.ForwardMessageTargetRepository?,
    serverId: String?,
): Boolean {
    val available by androidx.compose.runtime.produceState(false, repository, serverId) {
        val id = serverId?.trim()?.takeIf { it.isNotEmpty() }
        value = repository != null && id != null && repository.agentLoungeAvailable(build.raft.app.model.ServerId(id))
    }
    return available
}

/** web `ForwardComposerTargetList` `filteredEmpty`: "No destinations match this filter" over a Clear filter link. */
@Composable
internal fun RaftForwardDestinationFilterEmpty(onClear: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("forward-kind-filter-empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RaftText(
            text = stringResource(Res.string.thread_forward_kind_filter_empty),
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundHint
        )
        RaftTextLink(
            text = stringResource(Res.string.thread_forward_kind_filter_clear),
            onClick = onClear,
            modifier = Modifier.testTag("forward-kind-filter-empty-clear")
        )
    }
}
