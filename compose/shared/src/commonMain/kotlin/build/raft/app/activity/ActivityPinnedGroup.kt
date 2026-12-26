package build.raft.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityPinRow
import build.raft.app.data.InboxItem
import build.raft.app.data.activityPinRefOf
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftInboxItemLeadingDefaults
import build.raft.designsystem.components.RaftQuietUnreadDot
import build.raft.designsystem.components.RaftReorderDefaults
import build.raft.designsystem.components.RaftUnreadCount
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftReorderableItem
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.rememberRaftReorderState
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlin.math.abs

/** Pins shown before the "Show N more" toggle (web `ACTIVITY_PINS_SHOWN`). */
internal const val ACTIVITY_PINS_SHOWN: Int = 5

internal const val ACTIVITY_PINNED_HEADING_ITEM_KEY: String = "activity_pinned_heading"
internal const val ACTIVITY_PINNED_GROUP_ITEM_KEY: String = "activity_pinned_group"

internal const val ActivityPinsGroupTag: String = "inbox-pins"
internal const val ActivityPinsHeadingTag: String = "inbox-pins-heading"
internal const val ActivityPinsToggleTag: String = "inbox-pins-toggle"
internal const val ActivityPinsMoreTag: String = "inbox-pins-more"
internal const val ActivityPinsUnreadTag: String = "inbox-pins-unread"
internal const val ActivityPinsMarkedUnreadTag: String = "inbox-pins-marked-unread"

/**
 * UI view model passed into [SharedActivityPanelContent] / [SharedActivityList] for Activity Pins
 * (`#proj-chat:#78`). Disabled keeps the exact legacy Activity layout with zero extra rows.
 */
@Immutable
internal data class ActivityPinsUiState(
    val enabled: Boolean = false,
    val pins: List<ActivityPinRow> = emptyList(),
    val collapsed: Boolean = false,
    val expanded: Boolean = false,
    val onCollapsedChange: (Boolean) -> Unit = {},
    val onExpandedChange: (Boolean) -> Unit = {},
    val onTogglePin: (item: InboxItem, pinned: Boolean, outOfView: Boolean) -> Unit = { _, _, _ -> },
    val onReorder: (List<String>) -> Unit = {},
    val onUnpinPlaceholder: (InboxItem) -> Unit = {},
    val onCaptureObjectPinForUndo: (InboxItem) -> (() -> Unit)? = { null },
    val onOpenPlaceholder: ((ActivityPinRow) -> Unit)? = null,
) {
    val pinnedKeys: Set<String>
        get() = if (enabled && pins.isNotEmpty()) pins.mapTo(LinkedHashSet(pins.size)) { it.key } else emptySet()

    fun isPinned(item: InboxItem): Boolean = enabled && pins.any { it.key == item.key }

    fun pinRowFor(key: String): ActivityPinRow? = if (enabled) pins.firstOrNull { it.key == key } else null

    companion object {
        val Disabled = ActivityPinsUiState()
    }
}

/** Pure projection of the pins visible on screen: none while folded, first [ACTIVITY_PINS_SHOWN] before "Show more". */
internal fun shownActivityPins(
    pins: List<ActivityPinRow>,
    collapsed: Boolean,
    expanded: Boolean,
): List<ActivityPinRow> =
    when {
        collapsed || pins.isEmpty() -> emptyList()
        expanded || pins.size <= ACTIVITY_PINS_SHOWN -> pins
        else -> pins.take(ACTIVITY_PINS_SHOWN)
    }

/** Pure projection of visible pins after hiding rows currently waiting out a Done/Unfollow Undo toast. */
internal fun visibleActivityPins(
    pins: List<ActivityPinRow>,
    hiddenKeys: Set<String>,
): List<ActivityPinRow> =
    if (hiddenKeys.isEmpty() || pins.isEmpty()) pins else pins.filterNot { it.key in hiddenKeys }

/** Pure deduplication: removes pinned rows from the day-grouped list on the `All` filter. */
internal fun withoutPinnedActivityRows(
    items: List<InboxItem>,
    pinnedKeys: Set<String>,
    onAll: Boolean,
): List<InboxItem> =
    if (onAll && pinnedKeys.isNotEmpty()) items.filterNot { it.key in pinnedKeys } else items

/** Unread total and marked-unread flag among pins hidden behind collapse or "Show N more". */
internal data class HiddenActivityPinsUnreadSummary(
    val unreadCount: Int,
    val hasMarkedUnread: Boolean,
)

internal fun hiddenActivityPinsUnreadSummary(
    pins: List<ActivityPinRow>,
    shownCount: Int,
): HiddenActivityPinsUnreadSummary {
    val hidden = if (shownCount <= 0) pins else pins.drop(shownCount)
    var unread = 0
    var marked = false
    for (pin in hidden) {
        val count = pin.item.unreadCount.coerceAtLeast(0)
        unread += count
        if (count == 0 && pin.item.markedUnread) {
            marked = true
        }
    }
    return HiddenActivityPinsUnreadSummary(unreadCount = unread, hasMarkedUnread = marked)
}

/** True when [item] can be pinned/unpinned in Activity (excludes `MentionAction` and `System`). */
internal fun InboxItem.canPinInActivity(): Boolean = activityPinRefOf(this) != null

/**
 * Collapsible, drag-reorderable Pinned group rendered at the top of Activity's `All` list
 * (web `ActivityPinnedGroup.tsx` + `ActivityPinnedRows.tsx`, `#proj-chat:#78`).
 *
 * Uses a sticky header for `"Pinned <count> ▾"` (matching [activityDayHeadingItem]) and a single
 * reorderable item for the rows below it so scrolling pins stick at the top without breaking
 * drag-reorder geometry.
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.activityPinnedGroupItems(
    pins: List<ActivityPinRow>,
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onReorder: (List<String>) -> Unit,
    onDragStarted: () -> Unit = {},
    background: Color,
    horizontalPadding: Dp,
    rowGap: Dp,
    rowContent: @Composable (pin: ActivityPinRow, rowModifier: Modifier, dragging: Boolean) -> Unit,
) {
    if (pins.isEmpty()) return
    stickyHeader(key = ACTIVITY_PINNED_HEADING_ITEM_KEY, contentType = "activity_pinned_heading") {
        ActivityPinnedHeading(
            pins = pins,
            collapsed = collapsed,
            onCollapsedChange = onCollapsedChange,
            expanded = expanded,
            background = background,
            horizontalPadding = horizontalPadding,
        )
    }
    if (!collapsed) {
        item(key = ACTIVITY_PINNED_GROUP_ITEM_KEY, contentType = "activity_pinned_group") {
            ActivityPinnedRows(
                pins = pins,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                onReorder = onReorder,
                onDragStarted = onDragStarted,
                horizontalPadding = horizontalPadding,
                rowGap = rowGap,
                rowContent = rowContent,
            )
        }
    }
}

/**
 * Standalone composable version of the Pinned group for non-LazyColumn hosts and screenshot tests.
 */
@Composable
internal fun ActivityPinnedGroup(
    pins: List<ActivityPinRow>,
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onReorder: (List<String>) -> Unit,
    onDragStarted: () -> Unit = {},
    background: Color = RaftTheme.colors.layerCanvas,
    horizontalPadding: Dp,
    rowGap: Dp,
    modifier: Modifier = Modifier,
    rowContent: @Composable (pin: ActivityPinRow, rowModifier: Modifier, dragging: Boolean) -> Unit,
) {
    if (pins.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth().testTag(ActivityPinsGroupTag),
        verticalArrangement = Arrangement.spacedBy(rowGap),
    ) {
        ActivityPinnedHeading(
            pins = pins,
            collapsed = collapsed,
            onCollapsedChange = onCollapsedChange,
            expanded = expanded,
            background = background,
            horizontalPadding = horizontalPadding,
        )
        if (!collapsed) {
            ActivityPinnedRows(
                pins = pins,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                onReorder = onReorder,
                onDragStarted = onDragStarted,
                horizontalPadding = horizontalPadding,
                rowGap = rowGap,
                rowContent = rowContent,
            )
        }
    }
}

@Composable
internal fun ActivityPinnedHeading(
    pins: List<ActivityPinRow>,
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
    expanded: Boolean,
    background: Color,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val shownPins = remember(pins, collapsed, expanded) { shownActivityPins(pins, collapsed, expanded) }
    val hiddenSummary = remember(pins, shownPins.size) { hiddenActivityPinsUnreadSummary(pins, shownPins.size) }
    val headingLabel = stringResource(Res.string.activity_pins_heading)
    val expandedStateLabel = stringResource(Res.string.common_state_expanded)
    val collapsedStateLabel = stringResource(Res.string.common_state_collapsed)
    val unreadAria =
        if (hiddenSummary.unreadCount > 0) {
            stringResource(Res.string.activity_pins_unread, hiddenSummary.unreadCount)
        } else {
            null
        }
    val markedUnreadAria = stringResource(Res.string.home_sidebar_marked_unread)
    val headingMinHeight = if (RaftTheme.pointerInput == RaftPointerInput.Fine) 28.dp else 36.dp

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp)
                .background(background)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = horizontalPadding, vertical = 4.dp)
                .testTag(ActivityPinsHeadingTag)
                .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = headingMinHeight)
                    .raftClickable(
                        onClick = { onCollapsedChange(!collapsed) },
                        role = Role.Button,
                        shape = RoundedCornerShape(RaftRadius.Chip),
                        tier = RaftHoverTier.Subtle,
                    )
                    .padding(end = 6.dp)
                    .testTag(ActivityPinsToggleTag)
                    .semantics {
                        stateDescription = if (collapsed) collapsedStateLabel else expandedStateLabel
                    },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                text = headingLabel,
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foregroundMuted,
                maxLines = 1,
            )
            RaftText(
                text = pins.size.toString(),
                style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                color = colors.foregroundHint,
                maxLines = 1,
            )
            RaftLucideIcon(
                name = RaftLucideIconName.ChevronDown,
                modifier = Modifier.size(14.dp).rotate(if (collapsed) -90f else 0f),
                color = raftArgbHex(colors.foregroundHint),
            )
            if (collapsed) {
                ActivityPinsHiddenUnreadBadge(
                    unreadCount = hiddenSummary.unreadCount,
                    unreadAria = unreadAria,
                    hasMarkedUnread = hiddenSummary.hasMarkedUnread,
                    markedUnreadAria = markedUnreadAria,
                )
            }
        }
    }
}

@Composable
private fun ActivityPinnedRows(
    pins: List<ActivityPinRow>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onReorder: (List<String>) -> Unit,
    onDragStarted: () -> Unit,
    horizontalPadding: Dp,
    rowGap: Dp,
    rowContent: @Composable (pin: ActivityPinRow, rowModifier: Modifier, dragging: Boolean) -> Unit,
) {
    val shownPins = remember(pins, expanded) { shownActivityPins(pins, collapsed = false, expanded = expanded) }
    val hiddenSummary = remember(pins, shownPins.size) { hiddenActivityPinsUnreadSummary(pins, shownPins.size) }
    val unreadAria =
        if (hiddenSummary.unreadCount > 0) {
            stringResource(Res.string.activity_pins_unread, hiddenSummary.unreadCount)
        } else {
            null
        }
    val markedUnreadAria = stringResource(Res.string.home_sidebar_marked_unread)
    val moveUpLabel = stringResource(Res.string.server_panel_move_up)
    val moveDownLabel = stringResource(Res.string.server_panel_move_down)

    Column(
        modifier = Modifier.fillMaxWidth().testTag(ActivityPinsGroupTag),
        verticalArrangement = Arrangement.spacedBy(rowGap),
    ) {
        val reorderEnabled = shownPins.size >= 2
        val shownKeys = remember(shownPins) { shownPins.map { it.key } }
        val pinsByKey = remember(shownPins) { shownPins.associateBy { it.key } }
        val reorderState = rememberRaftReorderState(order = shownKeys, gap = rowGap, clampToEnds = true)
        // Keep the long-press context menu open on a stationary 500ms hold; only actual drag
        // movement (past 1px or swapping a slot) dismisses the menu and enters drag-reorder mode.
        val orderAtLiftRef = remember { arrayOfNulls<List<String>>(1) }
        if (!reorderState.dragging) {
            orderAtLiftRef[0] = null
        } else if (orderAtLiftRef[0] == null) {
            orderAtLiftRef[0] = reorderState.order
        }
        val dragMoved =
            isActivityPinDragActive(
                dragging = reorderState.dragging,
                liftedOffset = reorderState.liftedOffset,
                order = reorderState.order,
                orderAtLift = orderAtLiftRef[0],
            )
        LaunchedEffect(dragMoved) {
            if (dragMoved) {
                onDragStarted()
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(rowGap),
        ) {
            reorderState.order.forEach { pinKey ->
                val pin = pinsByKey[pinKey] ?: return@forEach
                androidx.compose.runtime.key(pinKey) {
                    val reorderModifier =
                        if (reorderEnabled) {
                            Modifier.raftReorderableItem(
                                state = reorderState,
                                key = pinKey,
                                onOrderChange = onReorder,
                                moveUpLabel = moveUpLabel,
                                moveDownLabel = moveDownLabel,
                                dragDistance = RaftReorderDefaults.DragDistance,
                                liftedRadius = RaftRadius.Control,
                            )
                        } else {
                            Modifier
                        }
                    rowContent(pin, reorderModifier, dragMoved)
                }
            }
        }
        if (pins.size > ACTIVITY_PINS_SHOWN) {
            val moreText =
                if (expanded) {
                    stringResource(Res.string.activity_pins_fewer)
                } else {
                    stringResource(Res.string.activity_pins_more, pins.size - shownPins.size)
                }
            // Align the Ghost Md button's label text with the row title column:
            // title starts at (horizontalPadding + Slot + 12dp gap), and RaftButton(Ghost, Md)
            // insets its label by (12dp paddingX + RaftStroke.Control) from the button's start edge.
            val moreButtonStartPadding =
                (horizontalPadding + RaftInboxItemLeadingDefaults.Slot - RaftStroke.Control).coerceAtLeast(0.dp)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .raftSafeAreaHorizontalPadding()
                        .padding(start = moreButtonStartPadding, end = horizontalPadding, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RaftButton(
                    text = moreText,
                    onClick = { onExpandedChange(!expanded) },
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag(ActivityPinsMoreTag),
                )
                if (!expanded) {
                    ActivityPinsHiddenUnreadBadge(
                        unreadCount = hiddenSummary.unreadCount,
                        unreadAria = unreadAria,
                        hasMarkedUnread = hiddenSummary.hasMarkedUnread,
                        markedUnreadAria = markedUnreadAria,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivityPinsHiddenUnreadBadge(
    unreadCount: Int,
    unreadAria: String?,
    hasMarkedUnread: Boolean,
    markedUnreadAria: String,
) {
    when {
        unreadCount > 0 ->
            Box(Modifier.testTag(ActivityPinsUnreadTag)) {
                RaftUnreadCount(
                    count = unreadCount,
                    contentDescription = unreadAria,
                    capped = false,
                )
            }
        hasMarkedUnread ->
            Box(Modifier.testTag(ActivityPinsMarkedUnreadTag)) {
                RaftQuietUnreadDot(contentDescription = markedUnreadAria)
            }
    }
}

/**
 * Whether a lifted pinned row has actually started moving (past 1px or swapped a slot), rather
 * than merely lifting on a stationary 500ms hold. Keeps the long-press context menu open until the
 * finger drags.
 */
internal fun isActivityPinDragActive(
    dragging: Boolean,
    liftedOffset: Float,
    order: List<String>,
    orderAtLift: List<String>?,
): Boolean =
    dragging && (abs(liftedOffset) > 1f || (orderAtLift != null && order != orderAtLift))
