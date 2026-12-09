package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_CHANNEL
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import build.raft.app.data.SidebarBulkMoveEntry
import build.raft.app.data.SidebarSectionAddCandidatePlace
import build.raft.app.data.sectionAddCandidatesFor
import build.raft.app.data.sidebarConversationSectionKey
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftIsFocused
import build.raft.designsystem.components.raftIsHovered
import build.raft.designsystem.components.raftIsPressed
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

internal object HomeCustomSectionAddTags {
    const val Sheet = "sidebar-custom-section-add-sheet"
    const val AddConversations = "sidebar-custom-section-add-conversations"
    const val CreateChannel = "sidebar-custom-section-create-channel"
    const val EmptyAddLine = "sidebar-custom-section-empty-add"
    const val PickerDialog = "sidebar-section-add-conversations"
    const val PickerList = "sidebar-section-add-list"
    fun option(id: String): String = "sidebar-section-add-option-$id"
}

/**
 * One conversation offered by a custom section's standalone "Add conversations" picker
 * (web `SidebarSectionCandidate`, slock#18661 / #triage:#589).
 */
internal data class RaftHomeSectionAddCandidate(
    val id: String,
    val label: String,
    val isDirectMessage: Boolean,
    val channelSymbol: String?,
    val bulkEntry: SidebarBulkMoveEntry,
    /** Name of the section this conversation is currently shown in; adding it moves it from there. */
    val where: String? = null,
    val memberId: String? = null,
    val isAgent: Boolean = false,
)

/**
 * Builds the standalone "Add conversations" picker list for custom section [targetSectionId]
 * (web `useSidebarMenuActions.ts` `sectionAddCandidates` + `sectionAddCandidatesFor`, slock#18661):
 * includes visible regular channels, external/joint channels, and non-hidden DMs shown outside
 * [targetSectionId], each annotated with its current section label (`where`).
 */
internal fun buildHomeSectionAddCandidates(
    targetSectionId: String,
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    hiddenDmIds: Set<String>,
    pinnedItems: List<SettingsServerSidebarPinnedItem>,
    sectionPlacements: List<SettingsServerSidebarSectionPlacement>,
    customSections: List<SettingsServerSidebarCustomSection>,
    joinedChannelsOnly: Boolean,
    serverPublicPageLive: Boolean,
    labels: RaftHomeShellLabels,
): List<RaftHomeSectionAddCandidate> {
    val visibleRegularChannels =
        filterHomeSidebarRegularChannels(
            channels = channels.filter { !it.isHomeExternalSectionChannel() },
            joinedChannelsOnly = joinedChannelsOnly,
        )
    val visibleExternalChannels =
        filterHomeSidebarExternalChannels(
            channels = channels.filter { it.isHomeExternalSectionChannel() },
            joinedChannelsOnly = joinedChannelsOnly,
        )
    val visibleChannels = visibleRegularChannels + visibleExternalChannels
    val visibleDms =
        directMessages.filter { dm ->
            dm.agentLounge == null && run {
                val mergedLoungeId = dm.mergedAgentLounge?.channelId
                val hidden = dm.id in hiddenDmIds && (mergedLoungeId == null || mergedLoungeId in hiddenDmIds)
                !hidden || dm.homeConversationBadgeProjection().hasUnread || dm.mentioned
            }
        }

    val allCandidates =
        visibleChannels.map { channel ->
            RaftHomeSectionAddCandidate(
                id = channel.id,
                label = channel.name,
                isDirectMessage = false,
                channelSymbol = channel.homeChannelSymbol(serverPublicPageLive),
                bulkEntry = toSidebarBulkMoveEntry(channel),
            )
        } +
            visibleDms.map { dm ->
                RaftHomeSectionAddCandidate(
                    id = dm.id,
                    label = dm.name,
                    isDirectMessage = true,
                    channelSymbol = null,
                    bulkEntry = toSidebarBulkMoveEntry(dm),
                    memberId = dm.presenceMemberId,
                    isAgent = dm.peerType?.equals("agent", ignoreCase = true) == true,
                )
            }

    val channelById = visibleChannels.associateBy { it.id }
    val dmById = visibleDms.associateBy { it.id }
    val sectionNameById = customSections.associate { it.id to it.name }

    fun labelOfSection(key: String): String? =
        when (key) {
            "system:pinned" -> labels.pinned
            "system:dms" -> labels.directMessages
            "system:joint" -> labels.external
            "system:channels" -> labels.channels
            else -> sectionNameById[key]
        }

    return sectionAddCandidatesFor(
        candidates = allCandidates,
        sectionId = targetSectionId,
        placeOf = { candidate ->
            val dm = dmById[candidate.id]
            val channel = channelById[candidate.id]
            val homeKey =
                when {
                    dm != null -> "system:dms"
                    channel != null -> if (channel.isHomeExternalSectionChannel()) "system:joint" else "system:channels"
                    else -> null
                } ?: return@sectionAddCandidatesFor null
            val peerKind =
                when (dm?.peerType?.trim()?.lowercase()) {
                    "agent" -> "agent"
                    "human", "user" -> "human"
                    else -> null
                }
            val peerId = dm?.presenceMemberId?.trim()?.takeIf { it.isNotEmpty() }
            val pinnedRef =
                if (dm != null) {
                    if (peerKind != null && peerId != null) SettingsServerSidebarPinnedItem(kind = peerKind, id = peerId) else null
                } else {
                    SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = candidate.id)
                }
            val key =
                sidebarConversationSectionKey(
                    channelId = candidate.id,
                    homeKey = homeKey,
                    pinnedRef = pinnedRef,
                    agentPeerId = if (peerKind == "agent") peerId else null,
                    pinnedRefs = pinnedItems,
                    sectionPlacements = sectionPlacements,
                    customSections = customSections,
                )
            val label = labelOfSection(key) ?: return@sectionAddCandidatesFor null
            SidebarSectionAddCandidatePlace(key = key, label = label)
        },
        withWhere = { candidate, where -> candidate.copy(where = where) },
    )
}

/**
 * Menu items for a custom section header `+` popover on wide/desktop viewports
 * (web `SidebarCustomSectionAddMenu`, slock#18661).
 */
internal fun raftHomeCustomSectionAddMenuItems(
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    canCreateChannel: Boolean = true,
): List<RaftBaseMenuItem> =
    buildList {
        add(
            RaftBaseMenuItem(
                id = "add-conversations",
                label = labels.addConversationsMenu,
                icon = RaftLucideIconName.ListPlus,
            )
        )
        if (canCreateChannel) {
            add(
                RaftBaseMenuItem(
                    id = "create-channel",
                    label = labels.createChannel,
                    icon = RaftLucideIconName.Hash,
                )
            )
        }
    }

/**
 * Phone bottom sheet for a custom section's `+` header action (web `SidebarCustomSectionAddMenu`
 * phone branch, slock#18661): section name as title, followed by "Add conversations" and
 * "Create channel" entry rows.
 */
@Composable
internal fun HomeSidebarCustomSectionAddSheet(
    sectionName: String,
    addConversationsLabel: String,
    createChannelLabel: String,
    onDismiss: () -> Unit,
    onAddConversations: () -> Unit,
    onCreateChannel: () -> Unit,
) {
    RaftSheet(
        onDismissRequest = onDismiss,
        title = sectionName,
        modifier = Modifier.testTag(HomeCustomSectionAddTags.Sheet),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            RaftListRow(
                title = addConversationsLabel,
                variant = RaftListRowVariant.Entry,
                action = true,
                onClick = {
                    onDismiss()
                    onAddConversations()
                },
                leading = { RaftSlotIcon(RaftLucideIconName.ListPlus) },
                modifier = Modifier.testTag(HomeCustomSectionAddTags.AddConversations),
            )
            RaftListRow(
                title = createChannelLabel,
                variant = RaftListRowVariant.Entry,
                action = true,
                onClick = {
                    onDismiss()
                    onCreateChannel()
                },
                leading = { RaftSlotIcon(RaftLucideIconName.Hash) },
                modifier = Modifier.testTag(HomeCustomSectionAddTags.CreateChannel),
            )
        }
    }
}

/**
 * Empty custom section clickable line (web `SidebarCustomSectionEmptyLine`, slock#18661 /
 * #triage:#589): replaces the static "No conversations" hint with a clickable "+ Add conversations"
 * control while keeping the exact same vertical height and text axis as `HomeSidebarSectionEmptyHint`.
 */
@Composable
internal fun HomeSidebarCustomSectionEmptyLine(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val interactionSource = rememberRaftInteractionSource()
    val hovered = raftIsHovered(interactionSource)
    val pressed = raftIsPressed(interactionSource)
    val focused = raftIsFocused(interactionSource)
    val ink = if (enabled && (hovered || pressed || focused)) colors.foreground else colors.foregroundHint
    // Match `HomeSidebarSectionEmptyHint` outer inset (12dp horizontal, 6dp vertical) while giving
    // the button a tight inner highlight pill (`-mx-1.5 -my-0.5 px-1.5 py-0.5` on web) so row height
    // stays identical to the previous static hint line. `raftClickable` widens the touch target to 44dp
    // without changing layout size.
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier =
                Modifier
                    .raftClickable(
                        enabled = enabled,
                        shape = RoundedCornerShape(RaftRadius.Sticker),
                        tier = RaftHoverTier.Subtle,
                        interactionSource = interactionSource,
                        role = Role.Button,
                        onClick = onClick,
                    )
                    .testTag(HomeCustomSectionAddTags.EmptyAddLine)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RaftLucideIcon(
                name = RaftLucideIconName.Plus,
                modifier = Modifier.size(12.dp),
                color = raftArgbHex(ink),
            )
            RaftText(
                text = label,
                style = RaftType.Caption,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Standalone "Add conversations" picker for an existing custom sidebar section
 * (web `SidebarSectionAddConversationsDialog standalone`, slock#18661 / #triage:#589):
 * Cancel instead of Skip, no step header, note stating that conversations in another section move
 * here, filter input, and a checklist showing each candidate's current section at the row's end.
 */
@Composable
internal fun RaftHomeSectionAddDialog(
    sectionName: String,
    candidates: List<RaftHomeSectionAddCandidate>,
    onDismiss: () -> Unit,
    onSubmit: (List<SidebarBulkMoveEntry>) -> Unit,
) {
    var query by remember { mutableStateOf(TextFieldValue("")) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val needle = query.text.trim().lowercase()
    val visibleCandidates =
        remember(candidates, needle) {
            if (needle.isEmpty()) {
                candidates
            } else {
                candidates.filter { it.label.lowercase().contains(needle) }
            }
        }
    val selectedEntries =
        remember(candidates, selectedIds) {
            candidates.filter { it.id in selectedIds }.map { it.bulkEntry }
        }
    val submitLabel =
        when (selectedEntries.size) {
            0 -> stringResource(Res.string.home_section_add_submit_zero)
            1 -> stringResource(Res.string.home_section_add_submit_one)
            else -> stringResource(Res.string.home_section_add_submit_other, selectedEntries.size)
        }
    val submit: () -> Unit = {
        if (selectedEntries.isNotEmpty()) {
            onSubmit(selectedEntries)
        }
    }

    RaftUnifiedDialog(
        title = stringResource(Res.string.home_section_add_title, sectionName),
        onDismiss = onDismiss,
        dismissOnOutsideTap = true,
        keyboardAvoidanceEnabled = true,
        presentation = RaftDialogPresentation.Sheet,
        maxWidth = 448.dp,
        commitLabel = submitLabel,
        onCommit = submit,
        commitEnabled = selectedEntries.isNotEmpty(),
    ) {
        val colors = RaftTheme.colors
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag(HomeCustomSectionAddTags.PickerDialog),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RaftText(
                text = stringResource(Res.string.home_section_add_moves),
                style = RaftTheme.typography.footnote,
                color = colors.foregroundHint,
            )
            val editor =
                rememberRaftDesignSystemEditor(
                    keyboardOptions = KeyboardOptions.Default,
                    keyboardActions = KeyboardActions.Default,
                    keyboardHeightChange = {},
                    focusRequester = remember { FocusRequester() },
                    autoFocus = false,
                    onFocus = {},
                    onBlur = {},
                )
            RaftTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().then(editor.modifier),
                placeholder = stringResource(Res.string.home_section_add_filter),
                leading = { RaftSlotIcon(RaftLucideIconName.Search) },
                keyboardOptions = editor.keyboardOptions,
            )
            RaftListRowGroup(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 288.dp)
                            .padding(4.dp)
                            .testTag(HomeCustomSectionAddTags.PickerList),
                ) {
                    if (visibleCandidates.isEmpty()) {
                        item(key = "empty") {
                            RaftText(
                                text = stringResource(Res.string.home_section_add_empty),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
                                style = RaftTheme.typography.footnote,
                                color = colors.foregroundHint,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        items(visibleCandidates, key = { it.id }) { candidate ->
                            val checked = candidate.id in selectedIds
                            val whereLabel = candidate.where?.let { stringResource(Res.string.home_section_add_where, it) }
                            val appBot =
                                if (candidate.isDirectMessage && candidate.isAgent) {
                                    rememberRaftMemberAppBot(candidate.memberId)
                                } else {
                                    null
                                }
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .raftClickable(
                                            shape = RoundedCornerShape(RaftRadius.Chip),
                                            tier = RaftHoverTier.Subtle,
                                            role = Role.Checkbox,
                                            onClick = {
                                                selectedIds =
                                                    if (checked) selectedIds - candidate.id else selectedIds + candidate.id
                                            },
                                        )
                                        .semantics {
                                            toggleableState = ToggleableState(checked)
                                            if (whereLabel != null) stateDescription = whereLabel
                                        }
                                        .testTag(HomeCustomSectionAddTags.option(candidate.id))
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RaftCheckboxIndicator(checked = checked, enabled = true)
                                CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) {
                                    if (candidate.isDirectMessage) {
                                        RaftLucideIcon(
                                            name = RaftLucideIconName.User,
                                            modifier = Modifier.size(14.dp),
                                            color = raftArgbHex(colors.foregroundMuted),
                                        )
                                    } else {
                                        HomeSidebarChannelGlyph(
                                            symbol = candidate.channelSymbol ?: "#",
                                            size = 14.dp,
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    RaftText(
                                        text = candidate.label,
                                        modifier = Modifier.weight(1f, fill = false),
                                        style = RaftTheme.typography.subhead,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (appBot != null) {
                                        RaftAppBotBadge(identity = appBot, botName = candidate.label)
                                    }
                                }
                                if (whereLabel != null) {
                                    RaftText(
                                        text = whereLabel,
                                        modifier = Modifier.widthIn(max = 160.dp).padding(start = 8.dp),
                                        style = RaftTheme.typography.footnote,
                                        color = colors.foregroundHint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = submitLabel,
                onClick = submit,
                enabled = selectedEntries.isNotEmpty(),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
            )
        }
    }
}
