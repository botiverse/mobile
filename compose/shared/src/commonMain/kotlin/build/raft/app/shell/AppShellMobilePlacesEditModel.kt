package build.raft.app.shell

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.mergeRaftMobilePlacesOrder
import build.raft.app.thread.key
import kotlin.math.floor

/** Which section of the in-popover Edit navigation bar surface a place belongs to. */
internal enum class MobilePlacesEditSection {
    TabBar,
    More,
}

/** Resolved insertion slot for a dragged tile across Tab bar and More. */
internal data class MobilePlacesDropTarget(
    val section: MobilePlacesEditSection,
    val index: Int,
)

/**
 * Live insertion-reflow preview while dragging a place tile:
 * - [state] is the re-ordered layout with the dragged item's origin slot closed and siblings
 *   shifted into their target slots.
 * - [placeholder] is the vacated dashed drop-placeholder slot where the dragged item will land.
 * - [refused] is true when the hovered cross-section move violates an invariant (e.g. trying to
 *   remove the last remaining tab bar place).
 */
internal data class MobilePlacesDragPreview(
    val state: MobilePlacesEditState,
    val placeholder: MobilePlacesDropTarget,
    val refused: Boolean = false,
)

/**
 * Deterministic grid geometry (in board-local pixels) for Edit navigation bar's Tab bar and More
 * sections. Computed purely from layout container dimensions — never from animated tile offsets —
 * so sliding siblings can never induce hit-test oscillation under a stationary pointer.
 */
internal data class MobilePlacesGridGeometry(
    val contentLeftPx: Float,
    val contentWidthPx: Float,
    val tileHeightPx: Float,
    val gapPx: Float,
    val tabBarTopPx: Float,
    val tabBarColumns: Int,
    val moreTopPx: Float,
    val moreColumns: Int,
) {
    fun columnsFor(section: MobilePlacesEditSection): Int =
        (if (section == MobilePlacesEditSection.TabBar) tabBarColumns else moreColumns).coerceAtLeast(1)

    fun cellWidthPx(section: MobilePlacesEditSection): Float {
        val cols = columnsFor(section)
        val free = (contentWidthPx - gapPx * (cols - 1)).coerceAtLeast(0f)
        return free / cols
    }

    fun slotRect(section: MobilePlacesEditSection, index: Int): Rect {
        val cols = columnsFor(section)
        val clampedIndex = index.coerceAtLeast(0)
        val cellWidth = cellWidthPx(section)
        val col = clampedIndex % cols
        val row = clampedIndex / cols
        val left = contentLeftPx + col * (cellWidth + gapPx)
        val sectionTop = if (section == MobilePlacesEditSection.TabBar) tabBarTopPx else moreTopPx
        val top = sectionTop + row * (tileHeightPx + gapPx)
        return Rect(left, top, left + cellWidth, top + tileHeightPx)
    }
}

/** Number of rows needed to display [itemCount] items in [columns] columns (at least [minRows]). */
internal fun mobilePlacesRowCount(itemCount: Int, columns: Int, minRows: Int = 1): Int {
    val cols = columns.coerceAtLeast(1)
    if (itemCount <= 0) return minRows.coerceAtLeast(1)
    return maxOf(minRows.coerceAtLeast(1), (itemCount + cols - 1) / cols)
}

/**
 * Pure-Kotlin state & operations for the phone Server Tab Popover's in-place
 * "Edit navigation bar" mode (Kirby #415 v9; server contract slock #16964).
 *
 * Server contract invariant:
 * `mobilePlaces` on `GET/PATCH /api/servers/:id/sidebar-order` is a single flat ordered list of
 * all places, while the user's chosen phone tab count (`1..maxTabBarCount`) is stored locally per
 * account × server in [MobilePhoneTabCountStore]. Removing a tab shrinks [tabBarIds] down to
 * [AppShellPhoneMinPlaceTabs] (1) without auto-backfilling from [moreIds], and Settings lives in
 * the popover's action rows rather than inside the places grid.
 */
internal data class MobilePlacesEditState(
    val tabBarIds: List<String>,
    val moreIds: List<String>,
    val maxTabBarCount: Int = AppShellPhoneMaxPlaceTabs,
    val defaultTabBarCount: Int = minOf(AppShellPhoneDefaultPlaceTabs, maxTabBarCount),
) {
    /** Unified flat visible order (`tabBarIds + moreIds`) ready to save via `SharedMobileRailPlacesStore.saveOrder`. */
    val orderedVisibleIds: List<String>
        get() = tabBarIds + moreIds

    /** Whether removing a place from [tabBarIds] is allowed (must keep at least 1 place tab on the bar). */
    val canRemoveFromTabBar: Boolean
        get() = tabBarIds.size > AppShellPhoneMinPlaceTabs

    fun sectionOf(placeId: String): MobilePlacesEditSection? =
        when {
            placeId in tabBarIds -> MobilePlacesEditSection.TabBar
            placeId in moreIds -> MobilePlacesEditSection.More
            else -> null
        }

    fun slotOf(placeId: String): MobilePlacesDropTarget? {
        val tabIndex = tabBarIds.indexOf(placeId)
        if (tabIndex >= 0) return MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, tabIndex)
        val moreIndex = moreIds.indexOf(placeId)
        if (moreIndex >= 0) return MobilePlacesDropTarget(MobilePlacesEditSection.More, moreIndex)
        return null
    }

    fun canMoveLeft(placeId: String): Boolean = orderedVisibleIds.indexOf(placeId) > 0

    fun canMoveRight(placeId: String): Boolean {
        val index = orderedVisibleIds.indexOf(placeId)
        return index in 0 until orderedVisibleIds.lastIndex
    }

    /**
     * Removes [placeId] from [tabBarIds] and places it at index 0 (front) of [moreIds], shrinking
     * [tabBarIds] by 1 without auto-backfilling from [moreIds].
     * No-op when `!canRemoveFromTabBar` (`tabBarIds.size <= 1`) or [placeId] is not in [tabBarIds].
     */
    fun removeFromTabBar(placeId: String): MobilePlacesEditState {
        if (!canRemoveFromTabBar) return this
        val fromIndex = tabBarIds.indexOf(placeId)
        if (fromIndex < 0) return this
        val remainingTabs = tabBarIds.toMutableList().apply { removeAt(fromIndex) }
        return copy(tabBarIds = remainingTabs, moreIds = listOf(placeId) + moreIds)
    }

    /**
     * Adds [placeId] from [moreIds] to the end of [tabBarIds].
     * - If `tabBarIds.size < maxTabBarCount`: appends [placeId] to [tabBarIds] (growing the bar by 1).
     * - If `tabBarIds.size == maxTabBarCount`: replaces the last tab with [placeId] and moves the
     *   displaced tab to index 0 (front) of [moreIds] — never drops a place.
     * No-op when [placeId] is not in [moreIds].
     */
    fun addToTabBar(placeId: String): MobilePlacesEditState {
        val fromMore = moreIds.indexOf(placeId)
        if (fromMore < 0) return this
        val remainingMore = moreIds.toMutableList().apply { removeAt(fromMore) }
        return if (tabBarIds.size < maxTabBarCount) {
            copy(tabBarIds = tabBarIds + placeId, moreIds = remainingMore)
        } else {
            val bumped = tabBarIds.last()
            copy(
                tabBarIds = tabBarIds.dropLast(1) + placeId,
                moreIds = listOf(bumped) + remainingMore,
            )
        }
    }

    /** Reorders an item within [tabBarIds] without disturbing [moreIds]. */
    fun reorderWithinTabBar(fromIndex: Int, toIndex: Int): MobilePlacesEditState {
        if (fromIndex !in tabBarIds.indices || toIndex !in tabBarIds.indices || fromIndex == toIndex) return this
        val nextTabs = tabBarIds.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        return copy(tabBarIds = nextTabs)
    }

    /** Reorders an item within [moreIds] without disturbing [tabBarIds]. */
    fun reorderWithinMore(fromIndex: Int, toIndex: Int): MobilePlacesEditState {
        if (fromIndex !in moreIds.indices || toIndex !in moreIds.indices || fromIndex == toIndex) return this
        val nextMore = moreIds.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        return copy(moreIds = nextMore)
    }

    /**
     * Moves [placeId] to [targetSection] at [targetIndex] (within-section or cross-section drag).
     * - Same section -> delegates to [reorderWithinTabBar] / [reorderWithinMore].
     * - More -> TabBar: inserts [placeId] at [targetIndex] in [tabBarIds]; if [tabBarIds] is under
     *   [maxTabBarCount], TabBar grows by 1; if already at [maxTabBarCount], the displaced last tab
     *   slides into index 0 (front) of [moreIds].
     * - TabBar -> More: requires [canRemoveFromTabBar] (`tabBarIds.size > 1`); shrinks [tabBarIds]
     *   by 1 (no auto-backfill) and inserts [placeId] at `targetIndex.coerceIn(0, moreIds.size)`.
     */
    fun moveAcrossSections(
        placeId: String,
        targetSection: MobilePlacesEditSection,
        targetIndex: Int,
    ): MobilePlacesEditState {
        val sourceSection = sectionOf(placeId) ?: return this
        return when {
            sourceSection == MobilePlacesEditSection.TabBar && targetSection == MobilePlacesEditSection.TabBar -> {
                val from = tabBarIds.indexOf(placeId)
                val to = targetIndex.coerceIn(0, tabBarIds.lastIndex.coerceAtLeast(0))
                reorderWithinTabBar(from, to)
            }
            sourceSection == MobilePlacesEditSection.More && targetSection == MobilePlacesEditSection.More -> {
                val from = moreIds.indexOf(placeId)
                val to = targetIndex.coerceIn(0, moreIds.lastIndex.coerceAtLeast(0))
                reorderWithinMore(from, to)
            }
            sourceSection == MobilePlacesEditSection.More && targetSection == MobilePlacesEditSection.TabBar -> {
                val fromMore = moreIds.indexOf(placeId)
                if (fromMore < 0) return this
                val remainingMore = moreIds.toMutableList().apply { removeAt(fromMore) }
                if (tabBarIds.size < maxTabBarCount) {
                    val clampedTarget = targetIndex.coerceIn(0, tabBarIds.size)
                    val nextTabs = tabBarIds.toMutableList().apply { add(clampedTarget, placeId) }
                    copy(tabBarIds = nextTabs, moreIds = remainingMore)
                } else {
                    val clampedTarget = targetIndex.coerceIn(0, (maxTabBarCount - 1).coerceAtLeast(0))
                    val expanded = tabBarIds.toMutableList().apply { add(clampedTarget, placeId) }
                    val bumped = expanded.removeAt(expanded.lastIndex)
                    copy(tabBarIds = expanded, moreIds = listOf(bumped) + remainingMore)
                }
            }
            else -> {
                if (!canRemoveFromTabBar) return this
                val fromTab = tabBarIds.indexOf(placeId)
                if (fromTab < 0) return this
                val remainingTabs = tabBarIds.toMutableList().apply { removeAt(fromTab) }
                val nextMore = moreIds.toMutableList()
                val clampedTarget = targetIndex.coerceIn(0, nextMore.size)
                nextMore.add(clampedTarget, placeId)
                copy(tabBarIds = remainingTabs, moreIds = nextMore)
            }
        }
    }

    /**
     * Computes the live insertion-reflow preview for [draggedPlaceId] hovering at [hoverTarget].
     * - When [hoverTarget] is null (pointer outside drop zones), restores the origin state and slot.
     * - When attempting TabBar -> More with only 1 tab on the bar, marks `refused = true` and keeps
     *   the origin slot intact.
     * - Otherwise returns the re-ordered state with origin closed and a vacated placeholder at
     *   `next.slotOf(draggedPlaceId)`.
     */
    fun liveDragPreview(
        draggedPlaceId: String,
        hoverTarget: MobilePlacesDropTarget?,
    ): MobilePlacesDragPreview? {
        val origin = slotOf(draggedPlaceId) ?: return null
        if (hoverTarget == null) {
            return MobilePlacesDragPreview(state = this, placeholder = origin, refused = false)
        }
        if (
            origin.section == MobilePlacesEditSection.TabBar &&
            hoverTarget.section == MobilePlacesEditSection.More &&
            !canRemoveFromTabBar
        ) {
            return MobilePlacesDragPreview(state = this, placeholder = origin, refused = true)
        }
        val next = moveAcrossSections(draggedPlaceId, hoverTarget.section, hoverTarget.index)
        val placeholder = next.slotOf(draggedPlaceId) ?: origin
        return MobilePlacesDragPreview(state = next, placeholder = placeholder, refused = false)
    }

    /** Moves [placeId] one slot earlier in the unified order (accessible "Move left"). */
    fun moveLeft(placeId: String): MobilePlacesEditState = moveByDelta(placeId, -1)

    /** Moves [placeId] one slot later in the unified order (accessible "Move right"). */
    fun moveRight(placeId: String): MobilePlacesEditState = moveByDelta(placeId, +1)

    private fun moveByDelta(placeId: String, delta: Int): MobilePlacesEditState {
        val all = orderedVisibleIds
        val from = all.indexOf(placeId)
        val to = from + delta
        if (from < 0 || to !in all.indices || delta == 0) return this
        val next = all.toMutableList().apply { add(to, removeAt(from)) }
        val split = tabBarIds.size.coerceIn(AppShellPhoneMinPlaceTabs, next.size)
        return copy(tabBarIds = next.take(split), moreIds = next.drop(split))
    }

    /**
     * Merges [orderedVisibleIds] back into [fullStoredKeys] while preserving hidden built-ins
     * (e.g. `artifacts` when flag is OFF, `members`/`computers`/`apps` for guests) and `app:` entries.
     */
    fun mergedWithStoredKeys(fullStoredKeys: List<String>): List<String> =
        mergeRaftMobilePlacesOrder(fullStoredKeys, orderedVisibleIds)

    companion object {
        fun fromVisibleIds(
            visibleIds: List<String>,
            maxTabBarCount: Int = AppShellPhoneMaxPlaceTabs,
            tabBarCount: Int = minOf(AppShellPhoneDefaultPlaceTabs, maxTabBarCount),
            defaultTabBarCount: Int = minOf(AppShellPhoneDefaultPlaceTabs, maxTabBarCount),
        ): MobilePlacesEditState {
            val clampedMax = maxTabBarCount.coerceAtLeast(AppShellPhoneMinPlaceTabs)
            val clampedDefault = defaultTabBarCount.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
            val clampedTabBarCount = tabBarCount.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
            val distinct = visibleIds.distinct()
            val tabCount = minOf(clampedTabBarCount, distinct.size)
            return MobilePlacesEditState(
                tabBarIds = distinct.take(tabCount),
                moreIds = distinct.drop(tabCount),
                maxTabBarCount = clampedMax,
                defaultTabBarCount = clampedDefault,
            )
        }

        fun fromMobilePlaces(
            mobilePlaces: List<RaftRailPlace>?,
            artifactsEnabled: Boolean,
            isGuest: Boolean,
            maxTabBarCount: Int = AppShellPhoneMaxPlaceTabs,
            tabBarCount: Int = minOf(AppShellPhoneDefaultPlaceTabs, maxTabBarCount),
            defaultTabBarCount: Int = minOf(AppShellPhoneDefaultPlaceTabs, maxTabBarCount),
            appsEnabled: Boolean = false,
        ): MobilePlacesEditState =
            fromVisibleIds(
                visibleIds =
                    appShellVisibleMobilePlaces(
                        mobilePlaces = mobilePlaces,
                        artifactsEnabled = artifactsEnabled,
                        isGuest = isGuest,
                        appsEnabled = appsEnabled,
                    ).map { it.key },
                maxTabBarCount = maxTabBarCount,
                tabBarCount = tabBarCount,
                defaultTabBarCount = defaultTabBarCount,
            )
    }
}

/**
 * Pure-Kotlin deterministic insertion-slot resolver against [geometry] (board-local pixels).
 *
 * Uses only the base state at lift time ([baseState]) and deterministic grid coordinates so
 * animated sibling motion never feeds back into hit-testing:
 * - Returns null when [pointerLocal] leaves the board by more than [outsideCancelMarginPx]
 *   (signals drag cancel / return to origin).
 * - Splits Tab bar vs More continuously at the vertical midline between the two sections so
 *   cross-section drags never flicker null across the separator.
 * - Projects onto row-major grid indices, clamping trailing empty space on the last row to the
 *   final valid insertion index.
 * - When dragging the sole remaining Tab bar item over More (`!baseState.canRemoveFromTabBar`),
 *   clamps back to `TabBar[0]` so dropping never leaves 0 tabs and no spurious ticks fire.
 */
internal fun resolveMobilePlacesInsertionTarget(
    pointerLocal: Offset,
    baseState: MobilePlacesEditState,
    draggedPlaceId: String,
    geometry: MobilePlacesGridGeometry,
    outsideCancelMarginPx: Float = 40f,
    moreDisplayRows: Int = 1,
): MobilePlacesDropTarget? {
    val originSection = baseState.sectionOf(draggedPlaceId) ?: return null
    if (geometry.contentWidthPx <= 0f || geometry.tileHeightPx <= 0f) return null

    val tabBarSlotCount =
        when (originSection) {
            MobilePlacesEditSection.TabBar -> baseState.tabBarIds.size
            MobilePlacesEditSection.More ->
                minOf(baseState.tabBarIds.size + 1, baseState.maxTabBarCount)
        }.coerceAtLeast(1)

    val moreSlotCount =
        when (originSection) {
            MobilePlacesEditSection.More -> baseState.moreIds.size
            MobilePlacesEditSection.TabBar ->
                if (baseState.canRemoveFromTabBar) baseState.moreIds.size + 1 else 0
        }

    val moreRowsForBounds =
        maxOf(
            1,
            moreDisplayRows,
            mobilePlacesRowCount(maxOf(moreSlotCount, baseState.moreIds.size), geometry.moreColumns),
        )
    val tabBarBottom = geometry.tabBarTopPx + geometry.tileHeightPx
    val moreBottom =
        geometry.moreTopPx +
            moreRowsForBounds * geometry.tileHeightPx +
            (moreRowsForBounds - 1).coerceAtLeast(0) * geometry.gapPx

    val leftBound = geometry.contentLeftPx - outsideCancelMarginPx
    val rightBound = geometry.contentLeftPx + geometry.contentWidthPx + outsideCancelMarginPx
    val topBound = geometry.tabBarTopPx - outsideCancelMarginPx
    val bottomBound = moreBottom + outsideCancelMarginPx
    if (
        pointerLocal.x < leftBound ||
        pointerLocal.x > rightBound ||
        pointerLocal.y < topBound ||
        pointerLocal.y > bottomBound
    ) {
        return null
    }

    val sectionDividerY = (tabBarBottom + geometry.moreTopPx) / 2f
    val targetSection =
        if (pointerLocal.y < sectionDividerY) {
            MobilePlacesEditSection.TabBar
        } else {
            MobilePlacesEditSection.More
        }

    if (targetSection == MobilePlacesEditSection.More && moreSlotCount == 0) {
        return MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 0)
    }

    val slotCount = if (targetSection == MobilePlacesEditSection.TabBar) tabBarSlotCount else moreSlotCount
    val cols = geometry.columnsFor(targetSection)
    val sectionTop = if (targetSection == MobilePlacesEditSection.TabBar) geometry.tabBarTopPx else geometry.moreTopPx
    val cellWidth = geometry.cellWidthPx(targetSection)
    val colStride = (cellWidth + geometry.gapPx).coerceAtLeast(1f)
    val rowStride = (geometry.tileHeightPx + geometry.gapPx).coerceAtLeast(1f)
    val maxRow = ((slotCount - 1) / cols).coerceAtLeast(0)
    val row = floor((pointerLocal.y - sectionTop + geometry.gapPx / 2f) / rowStride).toInt().coerceIn(0, maxRow)
    val col = floor((pointerLocal.x - geometry.contentLeftPx + geometry.gapPx / 2f) / colStride).toInt().coerceIn(0, cols - 1)
    val index = (row * cols + col).coerceIn(0, slotCount - 1)
    return MobilePlacesDropTarget(section = targetSection, index = index)
}
