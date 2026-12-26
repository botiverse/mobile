package build.raft.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.InboxItem
import build.raft.app.data.activityUpdateRevisionMessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.thread.key
import kotlinx.coroutines.flow.Flow

/**
 * Task #47 (Hands e7b1f0ce): on cold start Activity paints the cached snapshot, then the
 * fresh first page lands. LazyList keeps the previously first-visible key in place, so the
 * newest rows were inserted ABOVE the viewport (or, with stable order on, withheld behind
 * the "new updates" button) and the reader stayed on the old data.
 *
 * Scroll ownership (docs/programmatic-scroll-ownership-contract.md):
 * - Intent owner: the Activity entry session — the panel becoming active (route entry, cold
 *   start, return from a thread, app foreground). While armed, the reader has not moved the
 *   list since the page opened, so a genuine top update owns the top edge.
 * - User-override fence: the first observed `isScrollInProgress == true` (drag, fling, pull,
 *   title/tab scroll-to-top) retires the session until the next activation; the decision also
 *   requires the list to be parked at the very top and not scrolling at decision time.
 * - The anchor is applied with `requestScrollToItem(0)` in the same snapshot as the list
 *   change, so no delayed job exists that could outlive the fence.
 * A reader who already scrolled is never moved; they get the "new activity" pill instead.
 */
internal class ActivityEntryTopAnchorOwner {
    var armed: Boolean = false
        private set

    /** The panel became active: a new entry session owns the top edge. */
    fun arm() {
        armed = true
    }

    /** Any direct viewport movement replaces the entry intent. */
    fun retire() {
        armed = false
    }

    /** User-override fence: retires the session on the first scroll in progress. */
    suspend fun fenceUserScroll(scrollInProgress: Flow<Boolean>) {
        scrollInProgress.collect { scrolling -> if (scrolling) retire() }
    }
}

/**
 * True when the canonical snapshot should be adopted with the list kept at the top edge.
 * [genuineTopUpdate] excludes pagination appends and read/busy-state mutations (they do not
 * change the head of the list). [pullRefreshOwnsTop] is the user's own pull-to-refresh (in
 * flight or just completed), which also owns the top edge.
 *
 * [followParkedTop]: a list resting at index 0 / offset 0 follows the head like a live feed
 * even after the entry session retired (the reader scrolled away and came back). Without it,
 * LazyList keeps the old first key in place: new rows were inserted above a reader who was at
 * the top, or (pinned section label at index 0) the list stayed put while the "New activity"
 * pill claimed something was hidden above (iOS 1.15.0 report). The stable-order presentation
 * keeps its own "N updates" button and does not follow.
 */
internal fun activityShouldAnchorTopOnCanonicalSnapshot(
    entryOwnerArmed: Boolean,
    pullRefreshOwnsTop: Boolean,
    parkedAtTop: Boolean,
    scrollInProgress: Boolean,
    genuineTopUpdate: Boolean,
    followParkedTop: Boolean = false,
): Boolean =
    genuineTopUpdate && parkedAtTop && !scrollInProgress && (entryOwnerArmed || pullRefreshOwnsTop || followParkedTop)

/**
 * The root rule for the Activity list's top edge (artin, Hands b205bd89: "tap back to the top,
 * then it jumps to the second screen"): a list parked at its very top stays there across a
 * change that moves its head row. LazyList keeps the first visible row by key, so without this a
 * new or bumped row above a reader at the top carries the list down with the old head. The web
 * gets this for free (browsers don't scroll-anchor at scrollTop 0).
 *
 * Call it in the same snapshot as the list change, before the next measure (the state still holds
 * the previous layout): a same-snapshot `requestScrollToItem(0)`, no animation, no delayed job.
 * Never while a scroll is in progress (a drag, a fling, an animation owns the viewport); a reader
 * scrolled away keeps their row. Returns whether it pinned.
 *
 * [nearTopPx] widens "parked" to the web's rule (ThreadsInbox: `scrollTop < 50` counts as the top,
 * and a change then sets `scrollTop = 0`), [ActivityNearTopThreshold]; 0 keeps the very top only.
 * The head keys are [activityListHeadSignature]s, so a new day heading at the top counts as a move.
 */
internal fun LazyListState.keepTopIfParked(previousHeadKey: Any?, nextHeadKey: Any?, nearTopPx: Int = 0): Boolean {
    if (previousHeadKey == nextHeadKey || isScrollInProgress) return false
    if (!activityNearTop(nearTopPx)) return false
    requestScrollToItem(0)
    return true
}

/**
 * How near the top still counts as "at the top" (web slock ThreadsInbox `isNearTopRef =
 * scrollTop < 50`): a list within it follows new rows at the head and clears the pill.
 */
internal val ActivityNearTopThreshold: Dp = 50.dp

/**
 * How far the list is scrolled from its very top, in px: the first visible item's offset plus the
 * laid-out size of every item before it ([laidOutSizeOf], e.g. a stuck day heading, which LazyList
 * still lays out). Null when one of those items is not laid out (the list is further down).
 */
internal fun activityScrolledFromTopPx(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    laidOutSizeOf: (Int) -> Int?,
): Int? {
    var distance = firstVisibleItemScrollOffset
    for (index in 0 until firstVisibleItemIndex) distance += laidOutSizeOf(index) ?: return null
    return distance
}

/** The web's rule: at the very top, or less than [thresholdPx] from it. */
internal fun activityListNearTop(scrolledFromTopPx: Int?, thresholdPx: Int): Boolean =
    scrolledFromTopPx != null && (scrolledFromTopPx == 0 || scrolledFromTopPx < thresholdPx)

/** [activityListNearTop] for this list's current layout. [thresholdPx] 0 means the very top only. */
internal fun LazyListState.activityNearTop(thresholdPx: Int): Boolean {
    if (activityListParkedAtTop(firstVisibleItemIndex, firstVisibleItemScrollOffset)) return true
    if (thresholdPx <= 0) return false
    val laidOut = layoutInfo.visibleItemsInfo
    val distance =
        activityScrolledFromTopPx(firstVisibleItemIndex, firstVisibleItemScrollOffset) { index ->
            laidOut.firstOrNull { it.index == index }?.size
        }
    return activityListNearTop(distance, thresholdPx)
}

/**
 * What the top edge rule compares across a change: the first LazyColumn key as laid out AND the
 * first row's key. With day headings (#4410) the first laid-out item is a heading, and LazyList
 * anchors on it: when the head row's new activity moves it under a new "Today" heading, the head
 * row is unchanged but the old "Yesterday" heading (the anchor) moves down, and the list followed it,
 * leaving the new heading and the head row above the viewport with no pill. [rows] are the rows the
 * list lays out, in order.
 */
internal fun activityListHeadSignature(rows: List<InboxItem>, timeContext: RaftTimeContext?): String? {
    val head = rows.firstOrNull() ?: return null
    val firstLazyKey = activityConversationListEntries(listOf(head), timeContext).first().key
    return "$firstLazyKey|${head.key}"
}

/** The "↑ N new updates" pill (web `data-testid="inbox-new-updates"`). */
internal const val ActivityNewUpdatesPillTag = "activity-new-updates"

/** The list is at its very top edge (first row fully at the top). */
internal fun activityListParkedAtTop(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/**
 * The rows that now sit above the previous head (new or bumped). Appends, in-place field
 * updates and removing the head (Done/read) yield none.
 */
internal fun activityNewTopRowKeys(previousKeys: List<String>, nextKeys: List<String>): Set<String> {
    val previousHead = previousKeys.firstOrNull() ?: return emptySet()
    if (nextKeys.isEmpty()) return emptySet()
    val previousHeadIndex = nextKeys.indexOf(previousHead)
    if (previousHeadIndex >= 0) return nextKeys.subList(0, previousHeadIndex).toSet()
    val previous = previousKeys.toSet()
    return nextKeys.takeWhile { it !in previous }.toSet()
}

/**
 * The rows that ARRIVED above the previous head: rows that were not listed before, or rows whose
 * activity advanced (a new message / event, [activityUpdateRevisionMessageId]). This is what the
 * "new activity" pill counts (artin 2026-10-28: "顶部明明就两个未读 … 往下拉的时候，已读也会被计算上").
 *
 * [activityNewTopRowKeys] is positional: every row above the old head's new index. When a change
 * only REORDERS rows (e.g. the realtime order and a served page disagree about an unread head, so
 * the head drops back below rows the reader already passed), that set is every row above the
 * demoted head, read or unread, and the pill then counted each of them once scrolled past.
 * A row with no new activity never arrived, wherever it moved to.
 */
internal fun activityArrivedTopRowKeys(previousItems: List<InboxItem>, nextItems: List<InboxItem>): Set<String> {
    val moved = activityNewTopRowKeys(previousItems.map(InboxItem::key), nextItems.map(InboxItem::key))
    if (moved.isEmpty()) return moved
    val previousByKey = previousItems.associateBy(InboxItem::key)
    return nextItems
        .filter { item ->
            if (item.key !in moved) return@filter false
            val previous = previousByKey[item.key] ?: return@filter true
            val revision = item.activityUpdateRevisionMessageId()
            revision != null && revision != previous.activityUpdateRevisionMessageId()
        }
        .mapTo(linkedSetOf(), InboxItem::key)
}

/**
 * The pill's key set after a list change, as settleTopEdge applies it in the same snapshot:
 * cleared when the change keeps or anchors the list at the top ([listAtTop]), otherwise grown by
 * the rows that arrived ([activityArrivedTopRowKeys]). Rows the reader merely scrolled past never
 * enter it.
 */
internal fun activityPillKeysAfterChange(
    current: Set<String>,
    previousItems: List<InboxItem>,
    nextItems: List<InboxItem>,
    listAtTop: Boolean,
): Set<String> {
    if (listAtTop) return if (current.isEmpty()) current else emptySet()
    val arrived = activityArrivedTopRowKeys(previousItems, nextItems)
    return if (arrived.isEmpty() || current.containsAll(arrived)) current else current + arrived
}

/**
 * A new or bumped row now sits above the previous head. Appends, in-place field updates and
 * removing the head (Done/read) are not top updates.
 */
internal fun activityHasNewTopRow(previousKeys: List<String>, nextKeys: List<String>): Boolean =
    activityNewTopRowKeys(previousKeys, nextKeys).isNotEmpty()

/**
 * The "New activity" pill shows only while one of [newRowKeys] is laid out ABOVE the first
 * visible LazyColumn item. [lazyItemKeys] is the LazyColumn key order the person sees (section
 * labels and pinned rows included), so a row bumped into "All conversations" below the pinned
 * block, or a row already in the viewport, never raises the pill, and a list at the top never
 * shows it.
 */
internal fun activityNewRowsAboveViewport(
    newRowKeys: Set<String>,
    lazyItemKeys: List<String>,
    firstVisibleItemIndex: Int,
): Boolean = activityNewRowsAboveViewportCount(newRowKeys, lazyItemKeys, firstVisibleItemIndex) > 0

/**
 * The pill's count (web `thread.newUpdates`, artin 2026-10-21): how many of [newRowKeys] are laid
 * out above the first visible LazyColumn item. [newRowKeys] holds only rows not seen yet
 * ([activityUnseenNewRowKeys]).
 */
internal fun activityNewRowsAboveViewportCount(
    newRowKeys: Set<String>,
    lazyItemKeys: List<String>,
    firstVisibleItemIndex: Int,
): Int {
    if (newRowKeys.isEmpty() || firstVisibleItemIndex <= 0) return 0
    val end = minOf(firstVisibleItemIndex, lazyItemKeys.size)
    var count = 0
    for (index in 0 until end) {
        if (lazyItemKeys[index] in newRowKeys) count += 1
    }
    return count
}

/** A landed row the reader has scrolled into view is seen: it no longer counts for the pill. */
internal fun activityUnseenNewRowKeys(newRowKeys: Set<String>, visibleItemKeys: Set<String>): Set<String> =
    if (newRowKeys.isEmpty() || visibleItemKeys.none { it in newRowKeys }) newRowKeys else newRowKeys - visibleItemKeys

/**
 * True when Activity's Pinned group just appeared at index 0 (`false -> true`), e.g. pinning the
 * first row or initial `GET /api/activity/pins` landing after cached rows painted. Paired with
 * [keepTopIfParked] so LazyList does not anchor on the old day heading key and push the newly
 * inserted Pinned group above a reader parked near the top.
 */
internal fun activityShouldKeepTopOnPinnedGroupAppear(
    previousShowPinnedGroup: Boolean,
    showPinnedGroup: Boolean,
): Boolean = !previousShowPinnedGroup && showPinnedGroup

/**
 * Whether pinning a row happens out of view of the Pinned group, so the `"Pinned in Activity"`
 * confirmation toast should be shown. Shares the same `nearTop` boundary as [keepTopIfParked] so
 * a pin from near the top reveals the Pinned group in place (no toast) while a pin further down
 * leaves the viewport in place and shows the toast.
 */
internal fun activityPinFeedbackOutOfView(
    pinnedGroupCollapsed: Boolean,
    isAllFilter: Boolean,
    nearTop: Boolean,
): Boolean = pinnedGroupCollapsed || !isAllFilter || !nearTop

/**
 * Exact LazyColumn key order laid out by Activity, including the Pinned group's header/rows item
 * when visible, so [activityNewRowsAboveViewportCount] matches `listState.firstVisibleItemIndex`.
 */
internal fun activityLazyColumnItemKeys(
    showPinnedGroup: Boolean,
    pinnedGroupCollapsed: Boolean,
    conversationListEntries: List<ActivityConversationListEntry>,
): List<String> =
    buildList(conversationListEntries.size + if (showPinnedGroup) 2 else 0) {
        if (showPinnedGroup) {
            add(ACTIVITY_PINNED_HEADING_ITEM_KEY)
            if (!pinnedGroupCollapsed) {
                add(ACTIVITY_PINNED_GROUP_ITEM_KEY)
            }
        }
        for (entry in conversationListEntries) {
            add(entry.key)
        }
    }
