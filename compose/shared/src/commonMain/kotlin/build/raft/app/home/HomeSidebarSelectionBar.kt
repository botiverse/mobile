package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.RaftUiControlledMenu
import build.raft.app.components.RaftUiMenuItem
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_AGENT
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_CHANNEL
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import build.raft.app.data.SidebarBulkMoveEntry
import build.raft.app.data.SidebarBulkMoveItem
import build.raft.app.data.SidebarBulkMoveState
import build.raft.app.data.SidebarBulkMoveTarget
import build.raft.app.data.SidebarBulkMoveUndoEntry
import build.raft.app.data.normalizeSidebarSectionOrder
import build.raft.app.data.sidebarBulkMoveUpdate
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckbox
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftSelectionToolbar
import build.raft.designsystem.components.RaftSelectionToolbarActionSpec
import build.raft.designsystem.components.RaftSelectionToolbarClose
import build.raft.designsystem.components.RaftSelectionToolbarDefaults
import build.raft.designsystem.components.RaftSelectionToolbarDock
import build.raft.designsystem.components.RaftSelectionToolbarMore
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.raftToastAvoid
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme

private const val HOME_SIDEBAR_BULK_LEAVE_NAMES_SHOWN = 5

/** Test tags for Home sidebar multi-select controls (Parity #16b). */
internal object HomeSidebarSelectionTags {
    const val Bar = "home-sidebar-selection-bar"
    const val Move = "home-sidebar-selection-move"
    const val MarkRead = "home-sidebar-selection-mark-read"
    const val Pin = "home-sidebar-selection-pin"
    const val Leave = "home-sidebar-selection-leave"
    const val More = "home-sidebar-selection-more"
    const val Close = "home-sidebar-selection-close"
    const val LeaveConfirm = "home-sidebar-selection-leave-confirm"
    const val LeaveCancel = "home-sidebar-selection-leave-cancel"

    fun rowCheckbox(key: String): String = "home-sidebar-selection-row:$key"

    fun sectionCheckbox(sectionId: String): String = "home-sidebar-selection-section:$sectionId"
}

/** Resolved snapshot of one selected Home sidebar row in sidebar display order. */
internal data class HomeSidebarSelectedRowEntry(
    val key: String,
    val conversation: RaftHomeConversationItem,
    val bulkEntry: SidebarBulkMoveEntry,
    val pinned: Boolean,
    val hasUnread: Boolean,
    val canLeave: Boolean,
)

/**
 * Maps a sidebar conversation row to the [SidebarBulkMoveEntry] consumed by
 * [sidebarBulkMoveUpdate], matching [SharedHomeStore]'s section placement & typed-pin identity
 * (including `"user"` -> `"human"` peer normalization and legacy `channel:<dmId>` cleanup).
 */
internal fun toSidebarBulkMoveEntry(conversation: RaftHomeConversationItem): SidebarBulkMoveEntry {
    if (conversation.agentLounge != null) {
        return SidebarBulkMoveEntry(
            key = conversation.id,
            item = null,
            ref = SettingsServerSidebarPinnedItem(kind = "channel", id = conversation.id),
        )
    }
    if (conversation.isDirectMessageConversation()) {
        val peerKind =
            when (conversation.peerType?.trim()?.lowercase()) {
                "agent" -> "agent"
                "human", "user" -> "human"
                else -> null
            }
        val memberId = conversation.presenceMemberId?.trim()?.takeIf { it.isNotEmpty() }
        val isAgentDm = peerKind == SIDEBAR_SECTION_ITEM_KIND_AGENT && memberId != null
        val item =
            if (isAgentDm) {
                SidebarBulkMoveItem(kind = SIDEBAR_SECTION_ITEM_KIND_AGENT, id = memberId)
            } else {
                SidebarBulkMoveItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = conversation.id)
            }
        val staleItem =
            if (isAgentDm) {
                SidebarBulkMoveItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = conversation.id)
            } else {
                null
            }
        val ref =
            if (peerKind != null && memberId != null) {
                SettingsServerSidebarPinnedItem(kind = peerKind, id = memberId)
            } else {
                SettingsServerSidebarPinnedItem(kind = "channel", id = conversation.id)
            }
        val staleRef =
            if (peerKind != null && memberId != null) {
                SettingsServerSidebarPinnedItem(kind = "channel", id = conversation.id)
            } else {
                null
            }
        return SidebarBulkMoveEntry(
            key = conversation.id,
            item = item,
            ref = ref,
            staleRef = staleRef,
            staleItem = staleItem,
        )
    }
    return SidebarBulkMoveEntry(
        key = conversation.id,
        item = SidebarBulkMoveItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = conversation.id),
        ref = SettingsServerSidebarPinnedItem(kind = "channel", id = conversation.id),
    )
}

/**
 * Wraps a sidebar row with an interactive leading [RaftCheckbox] when sidebar multi-select is
 * active. In normal mode callers skip this wrapper completely so resting row layout is untouched.
 */
@Composable
internal fun HomeSidebarSelectableRowWrapper(
    rowKey: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.padding(start = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            RaftCheckbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag(HomeSidebarSelectionTags.rowCheckbox(rowKey)),
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            content(Modifier)
        }
    }
}

@Composable
private fun HomeSidebarSelectionGlyph(icon: RaftLucideIconName, size: Dp) {
    val ink =
        LocalRaftContentColor.current.takeIf { it != Color.Unspecified }
            ?: RaftTheme.colors.foreground
    RaftLucideIcon(
        name = icon,
        modifier = Modifier.size(size),
        color = raftArgbHex(ink),
    )
}

/**
 * Floating bottom selection toolbar for Home sidebar multi-select (web
 * `packages/web/src/features/sidebar/selection/SidebarSelectionBar.tsx`, Parity #16b):
 * - Count pill (`N selected`)
 * - Move to section menu (Default section, Pinned, custom sections in `sectionOrder`, New section…) + Undo toast
 * - Mark as read
 * - Pin / Unpin (flips to Unpin when every selected row is pinned) + Undo toast
 * - Leave (only shown when ≥ 1 selected row passes [canBulkLeaveHomeChannel]) + confirm dialog
 * - Overflow More menu + Close (`×`)
 */
@Composable
internal fun HomeSidebarSelectionBar(
    serverId: String,
    selectedRows: List<HomeSidebarSelectedRowEntry>,
    customSections: List<SettingsServerSidebarCustomSection>,
    sectionOrder: List<String>,
    sectionPlacements: List<SettingsServerSidebarSectionPlacement>,
    pinnedItems: List<SettingsServerSidebarPinnedItem>,
    labels: RaftHomeShellLabels,
    bottomSafeArea: Dp,
    onBulkMoveSidebarItems: (entries: List<SidebarBulkMoveEntry>, target: SidebarBulkMoveTarget) -> Unit,
    onUndoBulkMoveSidebarItems: (undo: List<SidebarBulkMoveUndoEntry>, removeEmptySectionId: String?, serverId: String?) -> Unit,
    onCreateSectionForSelection: (selectedRows: List<HomeSidebarSelectedRowEntry>, currentBulkState: SidebarBulkMoveState) -> Unit,
    onMarkSelectedRead: (conversationIds: List<String>) -> Unit,
    onBulkLeaveChannels: (channelIds: List<String>) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val toastHost = LocalRaftToastHostState.current
    val count = selectedRows.size
    val allPinned = selectedRows.isNotEmpty() && selectedRows.all { it.pinned }
    val leavableRows = remember(selectedRows) { selectedRows.filter { it.canLeave } }
    val iconSize = RaftSelectionToolbarDefaults.IconSize

    val moveAnchor = remember { RaftLiveRootAnchorRef(identity = "home_sidebar_selection_move") }
    val moreAnchor = remember { RaftLiveRootAnchorRef(identity = "home_sidebar_selection_more") }
    var moveMenuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var moreMenuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var moreFoldedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmingLeave by remember { mutableStateOf(false) }

    val toolbarA11yLabel = stringResource(Res.string.home_sidebar_selection_toolbar_a11y)
    val countLabel = stringResource(Res.string.home_sidebar_selection_count, count)
    val defaultSectionLabel = stringResource(Res.string.home_sidebar_selection_default_section)
    val moreLabel = stringResource(Res.string.home_sidebar_selection_more)
    val closeLabel = stringResource(Res.string.home_sidebar_selection_end)
    val undoLabel = stringResource(Res.string.common_undo)
    val pinActionLabel = if (allPinned) labels.unpin else labels.pin
    val pinActionIcon = if (allPinned) RaftLucideIconName.PinOff else RaftLucideIconName.Pin

    val movedHomeNone = stringResource(Res.string.home_sidebar_selection_moved_home_none)
    val movedHomeOne = stringResource(Res.string.home_sidebar_selection_moved_home_one)
    val movedHomeOtherTemplate = Res.string.home_sidebar_selection_moved_home_other
    val movedAllSkippedTemplate = Res.string.home_sidebar_selection_moved_all_skipped
    val movedNoneTemplate = Res.string.home_sidebar_selection_moved_none
    val movedOneTemplate = Res.string.home_sidebar_selection_moved_one
    val movedOtherTemplate = Res.string.home_sidebar_selection_moved_other
    val movedOneSkippedTemplate = Res.string.home_sidebar_selection_moved_one_skipped
    val movedOtherSkippedTemplate = Res.string.home_sidebar_selection_moved_other_skipped
    val markedReadNone = stringResource(Res.string.home_sidebar_selection_marked_read_none)
    val markedReadOne = stringResource(Res.string.home_sidebar_selection_marked_read_one)
    val leftOne = stringResource(Res.string.home_sidebar_selection_left_one)

    val orderedCustomSections =
        remember(customSections, sectionOrder) {
            val byId = customSections.associateBy { it.id }
            normalizeSidebarSectionOrder(sectionOrder, customSections).mapNotNull { byId[it] }
        }

    val currentBulkState =
        remember(sectionPlacements, pinnedItems) {
            SidebarBulkMoveState(
                sectionPlacements = sectionPlacements,
                pinned = pinnedItems,
            )
        }

    val allAlreadyAtTarget: (SidebarBulkMoveTarget) -> Boolean = { target ->
        if (selectedRows.isEmpty()) {
            false
        } else {
            val preview = sidebarBulkMoveUpdate(currentBulkState, selectedRows.map { it.bulkEntry }, target)
            preview.moved.isEmpty() && preview.skipped.isEmpty()
        }
    }

    val runBulkMove: (SidebarBulkMoveTarget, String) -> Unit = { target, destinationName ->
        val entries = selectedRows.map { it.bulkEntry }
        val result = sidebarBulkMoveUpdate(currentBulkState, entries, target)
        val movedCount = result.moved.size
        val skippedCount = result.skipped.size
        if (movedCount > 0) {
            onBulkMoveSidebarItems(entries, target)
        }
        val allSkipped = movedCount == 0 && skippedCount > 0
        val toastMessage =
            when {
                allSkipped ->
                    movedAllSkippedTemplate.format(listOf(destinationName)).resolve()
                target is SidebarBulkMoveTarget.Home && movedCount == 0 -> movedHomeNone
                target is SidebarBulkMoveTarget.Home && movedCount == 1 -> movedHomeOne
                target is SidebarBulkMoveTarget.Home ->
                    movedHomeOtherTemplate.format(listOf(movedCount)).resolve()
                movedCount == 0 -> movedNoneTemplate.format(listOf(destinationName)).resolve()
                movedCount == 1 && skippedCount > 0 ->
                    movedOneSkippedTemplate.format(listOf(destinationName, skippedCount)).resolve()
                movedCount == 1 ->
                    movedOneTemplate.format(listOf(destinationName)).resolve()
                skippedCount > 0 ->
                    movedOtherSkippedTemplate.format(listOf(movedCount, destinationName, skippedCount)).resolve()
                else ->
                    movedOtherTemplate.format(listOf(movedCount, destinationName)).resolve()
            }
        val undoServerId = serverId.takeIf { it.isNotBlank() }
        if (movedCount > 0 && result.undo.isNotEmpty()) {
            toastHost?.show(
                title = toastMessage,
                actionLabel = undoLabel,
                onAction = { onUndoBulkMoveSidebarItems(result.undo, null, undoServerId) },
            )
        } else {
            toastHost?.show(
                title = toastMessage,
                intent = if (allSkipped) RaftToastIntent.Error else null,
            )
        }
        onClear()
    }

    val runMarkRead: () -> Unit = {
        val unreadIds = selectedRows.filter { it.hasUnread }.map { it.conversation.id }
        if (unreadIds.isNotEmpty()) {
            onMarkSelectedRead(unreadIds)
        }
        val message =
            when (unreadIds.size) {
                0 -> markedReadNone
                1 -> markedReadOne
                else -> Res.string.home_sidebar_selection_marked_read_other.format(listOf(unreadIds.size)).resolve()
            }
        toastHost?.show(title = message)
        onClear()
    }

    val runPinToggle: () -> Unit = {
        if (allPinned) {
            runBulkMove(SidebarBulkMoveTarget.Home, labels.channels)
        } else {
            runBulkMove(SidebarBulkMoveTarget.Pinned, labels.pinnedTarget)
        }
    }

    val openMoveMenu: () -> Unit = {
        val anchor =
            moveAnchor.resolve(RaftPopoverLocalPoint.BottomStart)
                ?: moreAnchor.resolve(RaftPopoverLocalPoint.BottomEnd)
        anchor?.let { moveMenuAnchor = it }
    }

    val actionIcons =
        mapOf(
            "move" to RaftLucideIconName.FolderInput,
            "mark-read" to RaftLucideIconName.MessageSquareCheck,
            "pin" to pinActionIcon,
            "leave" to RaftLucideIconName.DoorOpen,
        )

    val actions =
        buildList {
            add(
                RaftSelectionToolbarActionSpec(
                    id = "move",
                    label = labels.moveToSection,
                    onClick = openMoveMenu,
                    enabled = count > 0,
                    secondary = false,
                    open = moveMenuAnchor != null,
                    modifier = Modifier.testTag(HomeSidebarSelectionTags.Move).raftCaptureLiveRootAnchor(moveAnchor),
                    icon = { HomeSidebarSelectionGlyph(RaftLucideIconName.FolderInput, iconSize) },
                )
            )
            add(
                RaftSelectionToolbarActionSpec(
                    id = "mark-read",
                    label = labels.markAsRead,
                    onClick = runMarkRead,
                    enabled = count > 0,
                    secondary = false,
                    modifier = Modifier.testTag(HomeSidebarSelectionTags.MarkRead),
                    icon = { HomeSidebarSelectionGlyph(RaftLucideIconName.MessageSquareCheck, iconSize) },
                )
            )
            add(
                RaftSelectionToolbarActionSpec(
                    id = "pin",
                    label = pinActionLabel,
                    onClick = runPinToggle,
                    enabled = count > 0,
                    secondary = true,
                    modifier = Modifier.testTag(HomeSidebarSelectionTags.Pin),
                    icon = { HomeSidebarSelectionGlyph(pinActionIcon, iconSize) },
                )
            )
            if (leavableRows.isNotEmpty()) {
                add(
                    RaftSelectionToolbarActionSpec(
                        id = "leave",
                        label = labels.leaveChannel,
                        onClick = { confirmingLeave = true },
                        enabled = count > 0,
                        secondary = true,
                        modifier = Modifier.testTag(HomeSidebarSelectionTags.Leave),
                        icon = { HomeSidebarSelectionGlyph(RaftLucideIconName.DoorOpen, iconSize) },
                    )
                )
            }
        }

    Box(modifier = modifier) {
        RaftSelectionToolbarDock(bottomSafeArea = bottomSafeArea) {
            RaftSelectionToolbar(
                count = countLabel,
                countValue = count.toString(),
                label = toolbarA11yLabel,
                modifier =
                    Modifier
                        .testTag(HomeSidebarSelectionTags.Bar)
                        .raftToastAvoid(enabled = true),
                actions = actions,
                more = { folded ->
                    RaftSelectionToolbarMore(
                        onClick = {
                            moreFoldedIds = folded.map { it.id }
                            moreAnchor.resolve(RaftPopoverLocalPoint.BottomEnd)?.let { moreMenuAnchor = it }
                        },
                        label = moreLabel,
                        tooltip = moreLabel,
                        enabled = count > 0,
                        open = moreMenuAnchor != null,
                        modifier = Modifier.testTag(HomeSidebarSelectionTags.More).raftCaptureLiveRootAnchor(moreAnchor),
                    ) {
                        HomeSidebarSelectionGlyph(RaftLucideIconName.Ellipsis, iconSize)
                    }
                },
                close = {
                    RaftSelectionToolbarClose(
                        onClick = onClear,
                        label = closeLabel,
                        modifier = Modifier.testTag(HomeSidebarSelectionTags.Close),
                    )
                },
            )
        }

        moveMenuAnchor?.let { anchor ->
            val items =
                buildList {
                    add(
                        RaftUiMenuItem(
                            id = "home",
                            label = defaultSectionLabel,
                            icon = RaftLucideIconName.FolderInput,
                            selected = allAlreadyAtTarget(SidebarBulkMoveTarget.Home),
                        )
                    )
                    add(
                        RaftUiMenuItem(
                            id = "pinned",
                            label = labels.pinnedTarget,
                            icon = RaftLucideIconName.Pin,
                            selected = allAlreadyAtTarget(SidebarBulkMoveTarget.Pinned),
                        )
                    )
                    orderedCustomSections.forEach { section ->
                        add(
                            RaftUiMenuItem(
                                id = "section:${section.id}",
                                label = section.sidebarSectionHeaderLabel(),
                                icon = RaftLucideIconName.FolderInput,
                                selected = allAlreadyAtTarget(SidebarBulkMoveTarget.Custom(section.id)),
                            )
                        )
                    }
                    add(
                        RaftUiMenuItem(
                            id = "create",
                            label = labels.newSectionMenu,
                            icon = RaftLucideIconName.FolderPlus,
                            dividerBefore = true,
                        )
                    )
                }
            RaftUiControlledMenu(
                expanded = true,
                anchor = anchor,
                items = items,
                onSelect = { actionId ->
                    moveMenuAnchor = null
                    when {
                        actionId == "home" -> runBulkMove(SidebarBulkMoveTarget.Home, defaultSectionLabel)
                        actionId == "pinned" -> runBulkMove(SidebarBulkMoveTarget.Pinned, labels.pinnedTarget)
                        actionId == "create" -> onCreateSectionForSelection(selectedRows, currentBulkState)
                        actionId.startsWith("section:") -> {
                            val sectionId = actionId.removePrefix("section:")
                            val section = orderedCustomSections.firstOrNull { it.id == sectionId }
                            if (section != null) {
                                runBulkMove(SidebarBulkMoveTarget.Custom(section.id), section.sidebarSectionHeaderLabel())
                            }
                        }
                    }
                },
                onDismiss = { moveMenuAnchor = null },
                verticalOffset = 8.dp,
                verticalPlacement = RaftFloatingVerticalPlacement.Above,
            )
        }

        moreMenuAnchor?.let { anchor ->
            val menuActions = actions.filter { it.id in moreFoldedIds }
            RaftUiControlledMenu(
                expanded = true,
                anchor = anchor,
                items =
                    menuActions.map { spec ->
                        RaftUiMenuItem(
                            id = spec.id,
                            label = spec.label,
                            icon = actionIcons[spec.id],
                            destructive = spec.id == "leave",
                            enabled = spec.enabled,
                        )
                    },
                onSelect = { id ->
                    moreMenuAnchor = null
                    menuActions.firstOrNull { it.id == id }?.onClick?.invoke()
                },
                onDismiss = { moreMenuAnchor = null },
                verticalOffset = 8.dp,
                verticalPlacement = RaftFloatingVerticalPlacement.Above,
            )
        }

        if (confirmingLeave && leavableRows.isNotEmpty()) {
            val skippedCount = (selectedRows.size - leavableRows.size).coerceAtLeast(0)
            HomeSidebarBulkLeaveConfirmDialog(
                channelNames = leavableRows.map { it.conversation.name },
                skippedCount = skippedCount,
                onDismiss = { confirmingLeave = false },
                onConfirm = {
                    confirmingLeave = false
                    val leaveIds = leavableRows.map { it.conversation.id }
                    onBulkLeaveChannels(leaveIds)
                    val message =
                        if (leaveIds.size == 1) {
                            leftOne
                        } else {
                            Res.string.home_sidebar_selection_left_other.format(listOf(leaveIds.size)).resolve()
                        }
                    toastHost?.show(title = message)
                    onClear()
                },
            )
        }
    }
}

@Composable
private fun HomeSidebarBulkLeaveConfirmDialog(
    channelNames: List<String>,
    skippedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val leaveCount = channelNames.size.coerceAtLeast(1)
    val shown = channelNames.take(HOME_SIDEBAR_BULK_LEAVE_NAMES_SHOWN).joinToString(", ") { "#$it" }
    val overflow = (channelNames.size - HOME_SIDEBAR_BULK_LEAVE_NAMES_SHOWN).coerceAtLeast(0)
    val title =
        if (leaveCount == 1) {
            stringResource(Res.string.home_sidebar_selection_leave_title_one)
        } else {
            stringResource(Res.string.home_sidebar_selection_leave_title_other, leaveCount)
        }
    val message =
        if (overflow > 0) {
            stringResource(Res.string.home_sidebar_selection_leave_message_more, shown, overflow)
        } else {
            stringResource(Res.string.home_sidebar_selection_leave_message, shown)
        }
    val confirmLabel =
        if (leaveCount == 1) {
            stringResource(Res.string.home_sidebar_selection_leave_confirm_one)
        } else {
            stringResource(Res.string.home_sidebar_selection_leave_confirm_other, leaveCount)
        }
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                modifier = Modifier.testTag(HomeSidebarSelectionTags.LeaveCancel),
            )
            RaftButton(
                text = confirmLabel,
                onClick = onConfirm,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.DoorOpen) },
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                modifier = Modifier.testTag(HomeSidebarSelectionTags.LeaveConfirm),
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftText(
                text = message,
                style = RaftTheme.typography.body,
                color = RaftTheme.colors.foreground,
            )
            if (skippedCount > 0) {
                val skippedText =
                    if (skippedCount == 1) {
                        stringResource(Res.string.home_sidebar_selection_leave_skipped_one)
                    } else {
                        stringResource(Res.string.home_sidebar_selection_leave_skipped_other, skippedCount)
                    }
                RaftBanner(
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    description = skippedText,
                )
            }
        }
    }
}
