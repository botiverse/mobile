package build.raft.app.thread

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftImeDiagnostics
import build.raft.app.compat.ui.raftImeBottomPx
import build.raft.app.compat.ui.raftKeyboardHeightExcludesNavigationBars

/*
 * IME geometry for the Thread page, applied in the layout phase.
 *
 * Root cause of the "page jitters while the keyboard slides up and a reply arrives" report
 * (Android, Huawei, 1.15.0):
 *
 * 1. The composer's bottom padding followed the keyboard through the compat
 *    `keyboardHeightChange` callback: composition reads `WindowInsets.ime`, a `LaunchedEffect`
 *    reports it, the page writes `composerKeyboardInsetDp`, and only the recomposition after that
 *    applies the padding. Every IME animation frame therefore landed two frames late (measured on
 *    the emulator: the composer used the IME height of frame n-2), so the composer and the newest
 *    message were dragged behind the keyboard on the way up and left a gap on the way down. A
 *    reply arriving mid-animation recomposes the whole page and stretches that lag further.
 * 2. With the forward (non-reverse) list layout, every shrink of the list viewport kept the first
 *    visible row in place and pushed the newest message below the composer for one frame; the
 *    bottom-correction collector then scrolled it back one frame later, and the next IME frame
 *    pushed it down again. The newest message bounced on alternate frames for the whole animation
 *    (measured: latest-row bottom alternating between the viewport end and +30..+100 px below it),
 *    and a realtime append added another frame where the new row sat below the fold until the
 *    follow-latest command caught up.
 *
 * The fixes below make `WindowInsets.ime` the single source of truth for the visible geometry and
 * apply it, and the forward list's tail anchoring, inside the same measure pass, so no frame shows
 * an intermediate position. The `keyboardHeightChange` callback keeps feeding the page's decision
 * state (kill-switch, focused-anchor handoff, layout probes); it no longer moves pixels.
 */

/**
 * Keyboard height in px with the per-platform meaning of the compat `keyboardHeightChange`
 * callback: Android reports `ime - navigationBars` (the page adds its bottom safe area back), iOS
 * reports the full keyboard frame.
 */
internal fun raftThreadKeyboardInsetPx(
    imeBottomPx: Int,
    navigationBottomPx: Int,
    excludesNavigationBars: Boolean,
): Int = (imeBottomPx - if (excludesNavigationBars) navigationBottomPx else 0).coerceAtLeast(0)

/**
 * The composer's bottom padding, following the live IME inset in the layout phase. Same formula as
 * [threadComposerBottomPadding] (which stays the single definition of the geometry), fed with the
 * inset of the frame being laid out instead of a state value that is two frames old.
 */
@Composable
internal fun Modifier.raftThreadComposerLiveKeyboardPadding(
    bottomSafeArea: Dp,
    keyboardInsetExcludesBottomSafeArea: Boolean,
): Modifier {
    val ime = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    // The host's report wins whenever no platform animation drives WindowInsets.ime, so a keyboard
    // that opens without an animation (Hands 1af517cc) still lifts the composer (RaftHostImeInsets).
    val hostIme = LocalRaftHostImeInsets.current
    val padding =
        remember(ime, navigationBars, hostIme, bottomSafeArea, keyboardInsetExcludesBottomSafeArea) {
            val measureMemory = RaftThreadComposerStableMeasureMemory()
            val imeDiagProbe = RaftImeDiagnostics.ComposerProbe()
            val reclampGeneration = mutableIntStateOf(0)
            Modifier.layout { measurable, constraints ->
                @Suppress("UNUSED_VARIABLE")
                val reclamp = reclampGeneration.intValue
                val keyboardPx =
                    raftThreadKeyboardInsetPx(
                        imeBottomPx = raftImeBottomPx(ime, hostIme, this),
                        navigationBottomPx = navigationBars.getBottom(this),
                        excludesNavigationBars = raftKeyboardHeightExcludesNavigationBars,
                    )
                val bottomPx =
                    threadComposerBottomPadding(
                        keyboardInsetDp = keyboardPx.toDp().value,
                        bottomSafeArea = bottomSafeArea,
                        keyboardInsetExcludesBottomSafeArea = keyboardInsetExcludesBottomSafeArea,
                    ).roundToPx().coerceAtLeast(0)
                RaftImeDiagnostics.onComposerLayout(imeDiagProbe, keyboardPx = keyboardPx, bottomPx = bottomPx, host = hostIme)
                // #338: the composer is measured with at least RAFT_THREAD_COMPOSER_KEPT_HEIGHT of the slot, not only
                // the slot less the keyboard, so it keeps its own height; where the slot is too short for it above the
                // keyboard (a landscape phone in the wide shell) it rises over what is above it instead of being
                // squashed (raftThreadComposerKeptPlacement).
                // #486: keep child measure constraints identical across IME frames while the composer fits comfortably
                // below `wanted.maxHeight` so Compose skips re-measuring the entire composer subtree on every frame.
                val wanted =
                    raftThreadComposerKeptConstraints(
                        constraints = constraints,
                        bottomPx = bottomPx,
                        keptPx = RAFT_THREAD_COMPOSER_KEPT_HEIGHT.roundToPx(),
                    )
                val measureConstraints =
                    if (
                        raftThreadComposerCanReuseMeasureConstraints(
                            stable = measureMemory.stableConstraints,
                            wanted = wanted,
                            lastMeasuredHeightPx = measureMemory.lastMeasuredHeightPx,
                            wasCapped = measureMemory.wasCapped,
                        )
                    ) {
                        requireNotNull(measureMemory.stableConstraints)
                    } else {
                        wanted
                    }
                val placeable = measurable.measure(measureConstraints)
                val overflowedWanted =
                    measureConstraints != wanted &&
                        wanted.maxHeight != Constraints.Infinity &&
                        placeable.height > wanted.maxHeight
                val clippedByStaleStable =
                    measureConstraints != wanted &&
                        measureConstraints.maxHeight != Constraints.Infinity &&
                        (wanted.maxHeight == Constraints.Infinity || measureConstraints.maxHeight < wanted.maxHeight) &&
                        placeable.height >= measureConstraints.maxHeight
                if (overflowedWanted || clippedByStaleStable) {
                    measureMemory.stableConstraints = null
                    measureMemory.lastMeasuredHeightPx = placeable.height
                    measureMemory.wasCapped = true
                    reclampGeneration.intValue += 1
                } else {
                    measureMemory.stableConstraints = measureConstraints
                    measureMemory.lastMeasuredHeightPx = placeable.height
                    measureMemory.wasCapped =
                        measureConstraints.maxHeight != Constraints.Infinity &&
                            placeable.height >= measureConstraints.maxHeight
                }
                val kept = raftThreadComposerKeptPlacement(constraints.maxHeight, placeable.height, bottomPx)
                layout(placeable.width, constraints.constrainHeight(kept.heightPx)) {
                    placeable.place(0, kept.yPx)
                }
            }
        }
    return this.then(padding)
}

private class RaftThreadComposerStableMeasureMemory {
    var stableConstraints: Constraints? = null
    var lastMeasuredHeightPx: Int = 0
    var wasCapped: Boolean = false
}

/**
 * Whether [raftThreadComposerLiveKeyboardPadding] can pass the previously cached [stable]
 * constraints instead of [wanted] during an IME animation frame, avoiding a full composer subtree
 * re-measure when the composer's intrinsic height is well below [wanted].maxHeight (`#proj-mobile:#486`).
 */
internal fun raftThreadComposerCanReuseMeasureConstraints(
    stable: Constraints?,
    wanted: Constraints,
    lastMeasuredHeightPx: Int,
    wasCapped: Boolean,
): Boolean {
    if (stable == null || wasCapped) return false
    if (stable.minWidth != wanted.minWidth || stable.maxWidth != wanted.maxWidth) return false
    if (stable.minHeight != wanted.minHeight) return false
    if (wanted.maxHeight == Constraints.Infinity) return stable.maxHeight == Constraints.Infinity
    return lastMeasuredHeightPx < wanted.maxHeight
}

/**
 * The room the composer keeps above the keyboard however short its slot (#338): a one-line field with its toolbar, a
 * reply quote over them, or a few lines of draft. Taller than that it is squashed as before, its field scrolling.
 */
internal val RAFT_THREAD_COMPOSER_KEPT_HEIGHT = 160.dp

/**
 * The composer's constraints in a slot of [constraints] with [bottomPx] of keyboard lift under it: the slot less the
 * lift (as before #338), but never less than [keptPx] of the slot.
 */
internal fun raftThreadComposerKeptConstraints(constraints: Constraints, bottomPx: Int, keptPx: Int): Constraints {
    val lift = bottomPx.coerceAtLeast(0)
    val maxHeight =
        if (constraints.maxHeight == Constraints.Infinity) Constraints.Infinity
        else maxOf(constraints.maxHeight - lift, minOf(constraints.maxHeight, keptPx)).coerceAtLeast(0)
    val minHeight = (constraints.minHeight - lift).coerceIn(0, maxHeight)
    return constraints.copy(minHeight = minHeight, maxHeight = maxHeight)
}

/** Where the composer goes in its slot: the slot's [heightPx], and the composer's top within it ([yPx], under 0 above it). */
internal data class RaftThreadComposerPlacement(val heightPx: Int, val yPx: Int)

/**
 * #338 (Reef's patrol item 8): the composer's place in a slot at most [maxHeightPx] tall with [bottomPx] of keyboard
 * lift under it. With room it is what it always was: the composer's [composerHeightPx] plus the lift, the composer at
 * the top. Where the slot can't hold both (a 914 x 411 phone in landscape, in the wide shell: the top bar, the
 * conversation's head and the keyboard leave about 40dp), the slot takes all it has and the composer keeps its full
 * height on top of the keyboard, rising over the messages and the head above it, so its field, its toolbar and Send
 * stay whole; squashed to the slot, its field was cut in half and Send was out of sight. Nothing changes without the
 * keyboard, as the composer always fits its slot then.
 */
internal fun raftThreadComposerKeptPlacement(maxHeightPx: Int, composerHeightPx: Int, bottomPx: Int): RaftThreadComposerPlacement {
    val wanted = composerHeightPx + bottomPx.coerceAtLeast(0)
    if (maxHeightPx == Constraints.Infinity || wanted <= maxHeightPx) return RaftThreadComposerPlacement(wanted, 0)
    return RaftThreadComposerPlacement(maxHeightPx, maxHeightPx - wanted)
}

/**
 * How many pixels the live software keyboard lifts the composer above its resting height
 * ([threadComposerBottomPadding] with keyboard vs without), for [raftToastAvoid].
 *
 * Subtracting the raw `imeBottomPx` instead of the incremental lift over-subtracts the resting
 * bottom safe area (navigation bar on Android, home indicator on iOS) and lets `heldPagePx` drop
 * below the composer's true resting height.
 */
internal fun raftThreadComposerKeyboardLiftPx(
    imeBottomPx: Int,
    navigationBottomPx: Int,
    excludesNavigationBars: Boolean,
    bottomSafeArea: Dp,
    keyboardInsetExcludesBottomSafeArea: Boolean,
    density: Density,
): Float =
    with(density) {
        val keyboardPx =
            raftThreadKeyboardInsetPx(
                imeBottomPx = imeBottomPx,
                navigationBottomPx = navigationBottomPx,
                excludesNavigationBars = excludesNavigationBars,
            )
        val livePadding =
            threadComposerBottomPadding(
                keyboardInsetDp = keyboardPx.toDp().value,
                bottomSafeArea = bottomSafeArea,
                keyboardInsetExcludesBottomSafeArea = keyboardInsetExcludesBottomSafeArea,
            )
        val restingPadding =
            threadComposerBottomPadding(
                keyboardInsetDp = 0f,
                bottomSafeArea = bottomSafeArea,
                keyboardInsetExcludesBottomSafeArea = keyboardInsetExcludesBottomSafeArea,
            )
        (livePadding - restingPadding).toPx().coerceAtLeast(0f)
    }

@Composable
internal fun rememberThreadComposerKeyboardLiftPx(
    bottomSafeArea: Dp,
    keyboardInsetExcludesBottomSafeArea: Boolean,
): Density.() -> Float {
    val ime = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    val hostIme = LocalRaftHostImeInsets.current
    return remember(ime, navigationBars, hostIme, bottomSafeArea, keyboardInsetExcludesBottomSafeArea) {
        {
            raftThreadComposerKeyboardLiftPx(
                imeBottomPx = raftImeBottomPx(ime, hostIme, this),
                navigationBottomPx = navigationBars.getBottom(this),
                excludesNavigationBars = raftKeyboardHeightExcludesNavigationBars,
                bottomSafeArea = bottomSafeArea,
                keyboardInsetExcludesBottomSafeArea = keyboardInsetExcludesBottomSafeArea,
                density = this,
            )
        }
    }
}

/** What the forward thread list does in the measure pass that sees a new viewport or tail. */
internal enum class ThreadTailLayoutAnchor {
    /** Leave the list position alone. */
    None,

    /** Lay the list out with its last row (the trailing spacer) ending at the viewport end. */
    PinTail,
}

internal data class ThreadTailLayoutAnchorState(
    val reverseLayout: Boolean,
    /** The viewport controller is parked on the newest message (`FollowingLatest`). */
    val followingLatest: Boolean,
    /** A drag, fling or programmatic scroll owns the viewport right now. */
    val scrollInProgress: Boolean,
    /**
     * In the previous layout the newest content was parked: the trailing row ended at the viewport
     * end, or all content fit inside the viewport (see [threadTailParkedInPreviousLayout]).
     */
    val previousTailAtRenderedBottom: Boolean,
    val previousViewportPx: Int,
    val nextViewportPx: Int,
    val previousItemCount: Int,
    val nextItemCount: Int,
    val previousFirstMessageId: String?,
    val nextFirstMessageId: String?,
    val previousLastMessageId: String?,
    val nextLastMessageId: String?,
    /**
     * A newer-page cycle is loading or settling. The newer-page restoration owns the viewport
     * (it restores a captured exact offset on settle), so the anchor must not move it for any
     * change, the same fence the keyboard bottom correction honours.
     */
    val newerPageCycleActive: Boolean,
    /** Newer history exists (`canLoadMoreAfter`): an append is pagination, not a realtime tail. */
    val newerHistoryAvailable: Boolean,
    /** The task #990 kill-switch policy; `SuppressWhileImeOpen` disables the anchor entirely. */
    val imeProgrammaticViewportPolicy: ThreadImeProgrammaticViewportPolicy =
        ThreadImeProgrammaticViewportPolicy.AllowWhileImeOpen,
    /**
     * True when the list was at the top (`!canScrollBackward && !canScrollForward`) and all
     * previously laid-out content plus content padding still fits inside [nextViewportPx]. A
     * viewport shrink cannot push the tail below the fold then, so calling `requestScrollToItem`
     * on every IME frame is wasted layout churn (`#proj-mobile:#486`).
     */
    val previousContentFitsNextViewport: Boolean = false,
)

/**
 * Same-pass tail anchoring for the forward (non-reverse) list. A reversed list keeps the newest
 * row at the bottom by construction and never needs this.
 *
 * Applies only while the newest message owns the viewport (parked at the rendered bottom,
 * `FollowingLatest`, nothing scrolling, no newer-page cycle), and only for the two structural
 * changes that would otherwise push the tail below the fold for a frame: the viewport shrinking
 * (keyboard rising, composer growing) and a genuine tail append. Pagination, prepends, list
 * replacement and any user movement leave the position untouched, so the programmatic-scroll
 * ownership fences of the page (focused-message sessions, older/newer page restoration, drag) are
 * unaffected. On stop-loss platforms (`SuppressWhileImeOpen`) it never moves the list: the
 * anchor is mostly an IME-time correction and those platforms must not reposition while the
 * keyboard animates; they keep the pre-existing correction paths and their kill-switch gates.
 */
internal fun resolveThreadTailLayoutAnchor(state: ThreadTailLayoutAnchorState): ThreadTailLayoutAnchor {
    if (state.imeProgrammaticViewportPolicy == ThreadImeProgrammaticViewportPolicy.SuppressWhileImeOpen) {
        return ThreadTailLayoutAnchor.None
    }
    if (state.reverseLayout || !state.followingLatest || state.scrollInProgress) return ThreadTailLayoutAnchor.None
    if (state.newerPageCycleActive) return ThreadTailLayoutAnchor.None
    if (!state.previousTailAtRenderedBottom) return ThreadTailLayoutAnchor.None
    if (state.previousViewportPx <= 0 || state.nextViewportPx <= 0 || state.nextItemCount <= 0) {
        return ThreadTailLayoutAnchor.None
    }
    val viewportShrank = state.nextViewportPx < state.previousViewportPx
    val tailAppended =
        !state.newerHistoryAvailable &&
            state.nextItemCount > state.previousItemCount &&
            state.previousItemCount > 0 &&
            state.previousFirstMessageId == state.nextFirstMessageId &&
            state.nextLastMessageId != null &&
            state.previousLastMessageId != state.nextLastMessageId
    val sameItems =
        state.nextItemCount == state.previousItemCount &&
            state.previousFirstMessageId == state.nextFirstMessageId &&
            state.previousLastMessageId == state.nextLastMessageId
    return when {
        tailAppended -> ThreadTailLayoutAnchor.PinTail
        viewportShrank && sameItems && !state.previousContentFitsNextViewport -> ThreadTailLayoutAnchor.PinTail
        else -> ThreadTailLayoutAnchor.None
    }
}

/** The page inputs [raftThreadTailLayoutAnchor] reads at measure time. */
internal data class ThreadTailLayoutAnchorInputs(
    val reverseLayout: Boolean,
    val followingLatest: Boolean,
    val itemCount: Int,
    val firstMessageId: String?,
    val lastMessageId: String?,
    val newerPageCycleActive: Boolean,
    val newerHistoryAvailable: Boolean,
    val imeProgrammaticViewportPolicy: ThreadImeProgrammaticViewportPolicy,
)

/** A run of consecutive pinned passes started or ended; logged instead of every pinned frame. */
internal sealed interface ThreadTailLayoutAnchorTransition {
    data class Started(val state: ThreadTailLayoutAnchorState) : ThreadTailLayoutAnchorTransition

    data class Ended(val pinnedPasses: Int) : ThreadTailLayoutAnchorTransition
}

private class ThreadTailLayoutAnchorMemory {
    var viewportPx: Int = -1
    var itemCount: Int = -1
    var firstMessageId: String? = null
    var lastMessageId: String? = null
    var pinnedPasses: Int = 0
}

/**
 * Applies [resolveThreadTailLayoutAnchor] to the thread list inside the measure pass that receives
 * the new viewport height (or the new tail), through `LazyListState.requestScrollToItem`, which
 * takes effect in the list's own measure right after this one. No coroutine, no extra frame, so
 * there is nothing for the follow-latest command or the bottom-correction collector to fight: when
 * they run, the tail is already at the bottom and their scroll is a no-op.
 *
 * [onTransition] reports only the start and the end of a run of pinned passes (an IME animation
 * pins on every frame), so diagnostics stay out of the per-frame path.
 */
@Composable
internal fun Modifier.raftThreadTailLayoutAnchor(
    listState: ThreadListViewport,
    inputs: ThreadTailLayoutAnchorInputs,
    onTransition: (ThreadTailLayoutAnchorTransition) -> Unit = {},
): Modifier {
    val currentInputs: State<ThreadTailLayoutAnchorInputs> = rememberUpdatedState(inputs)
    val currentOnTransition = rememberUpdatedState(onTransition)
    val anchor =
        remember(listState) {
            val memory = ThreadTailLayoutAnchorMemory()
            Modifier.layout { measurable, constraints ->
                // Observed on purpose: a new tail must re-run this pass before the list measures it.
                val next = currentInputs.value
                val nextViewportPx = if (constraints.hasBoundedHeight) constraints.maxHeight else -1
                var pinned = false
                if (!next.reverseLayout) {
                    val state =
                        Snapshot.withoutReadObservation {
                            ThreadTailLayoutAnchorState(
                                reverseLayout = next.reverseLayout,
                                followingLatest = next.followingLatest,
                                scrollInProgress = listState.isScrollInProgress,
                                previousTailAtRenderedBottom = listState.raw.threadTailParkedInPreviousLayout(),
                                previousViewportPx = memory.viewportPx,
                                nextViewportPx = nextViewportPx,
                                previousItemCount = memory.itemCount,
                                nextItemCount = next.itemCount,
                                previousFirstMessageId = memory.firstMessageId,
                                nextFirstMessageId = next.firstMessageId,
                                previousLastMessageId = memory.lastMessageId,
                                nextLastMessageId = next.lastMessageId,
                                newerPageCycleActive = next.newerPageCycleActive,
                                newerHistoryAvailable = next.newerHistoryAvailable,
                                imeProgrammaticViewportPolicy = next.imeProgrammaticViewportPolicy,
                                previousContentFitsNextViewport =
                                    listState.raw.threadContentFitsViewport(nextViewportPx),
                            )
                        }
                    if (resolveThreadTailLayoutAnchor(state) == ThreadTailLayoutAnchor.PinTail) {
                        listState.raw.requestScrollToItem(next.itemCount - 1)
                        listState.noteRawViewportWrite(ThreadViewportOwnerTag.TailLayoutAnchor)
                        pinned = true
                        if (memory.pinnedPasses == 0) {
                            currentOnTransition.value(ThreadTailLayoutAnchorTransition.Started(state))
                        }
                        memory.pinnedPasses++
                    }
                }
                if (!pinned && memory.pinnedPasses > 0) {
                    currentOnTransition.value(ThreadTailLayoutAnchorTransition.Ended(memory.pinnedPasses))
                    memory.pinnedPasses = 0
                }
                memory.viewportPx = nextViewportPx
                memory.itemCount = next.itemCount
                memory.firstMessageId = next.firstMessageId
                memory.lastMessageId = next.lastMessageId
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
        }
    return this.then(anchor)
}

/**
 * Whether the newest content was parked in the last laid-out pass: the list's final row flush
 * with the viewport end, or everything fitting inside the viewport (the tail then sits above the
 * viewport end, and a keyboard shrinking the viewport below the content height must still keep it
 * on the composer). Reads the previous layout only (index and count from the same snapshot), so it
 * stays correct in the pass where composition has already appended a row the list has not
 * measured yet.
 */
internal fun androidx.compose.foundation.lazy.LazyListState.threadTailParkedInPreviousLayout(): Boolean {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull()
    return threadTailParkedInPreviousLayout(
        tailVisible = last != null && last.index == info.totalItemsCount - 1,
        tailOffsetPx = last?.offset ?: 0,
        tailSizePx = last?.size ?: 0,
        viewportEndPx = info.viewportEndOffset,
        canScrollForward = canScrollForward,
        canScrollBackward = canScrollBackward,
    )
}

internal fun threadTailParkedInPreviousLayout(
    tailVisible: Boolean,
    tailOffsetPx: Int,
    tailSizePx: Int,
    viewportEndPx: Int,
    canScrollForward: Boolean,
    canScrollBackward: Boolean,
): Boolean {
    if (!tailVisible) return false
    if (!canScrollForward && !canScrollBackward) return true
    return threadTailEndsAtViewportEnd(tailOffsetPx, tailSizePx, viewportEndPx)
}

internal fun threadTailEndsAtViewportEnd(tailOffsetPx: Int, tailSizePx: Int, viewportEndPx: Int): Boolean =
    kotlin.math.abs(tailOffsetPx + tailSizePx - viewportEndPx) <= ThreadBackToBottomTolerancePx

/**
 * Whether a forward list's previously laid-out content (including before/after content padding)
 * still fits completely inside [nextViewportPx] without scrolling. Used by
 * [raftThreadTailLayoutAnchor] to avoid redundant `requestScrollToItem` calls on every IME frame
 * when all rows already fit above the keyboard (`#proj-mobile:#486`).
 */
internal fun androidx.compose.foundation.lazy.LazyListState.threadContentFitsViewport(nextViewportPx: Int): Boolean {
    if (nextViewportPx <= 0 || canScrollBackward || canScrollForward) return false
    val info = layoutInfo
    if (info.totalItemsCount <= 0) return false
    val last = info.visibleItemsInfo.lastOrNull() ?: return false
    if (last.index != info.totalItemsCount - 1) return false
    return threadContentFitsViewport(
        viewportStartOffsetPx = info.viewportStartOffset,
        afterContentPaddingPx = info.afterContentPadding,
        tailOffsetPx = last.offset,
        tailSizePx = last.size,
        nextViewportPx = nextViewportPx,
    )
}

internal fun threadContentFitsViewport(
    viewportStartOffsetPx: Int,
    afterContentPaddingPx: Int,
    tailOffsetPx: Int,
    tailSizePx: Int,
    nextViewportPx: Int,
): Boolean {
    if (nextViewportPx <= 0) return false
    val beforeContentPaddingPx = (-viewportStartOffsetPx).coerceAtLeast(0)
    val contentBottomPx = beforeContentPaddingPx + tailOffsetPx + tailSizePx + afterContentPaddingPx.coerceAtLeast(0)
    return contentBottomPx <= nextViewportPx
}

/*
 * A task's head being edited while the keyboard comes up (artin, Android 1.39.0: Add a description
 * on task #204). The thread list is bottom-up (`reverseLayout`), so a viewport shrinking under it
 * keeps its bottom row where it was and pushes everything else up: on each keyboard frame the head
 * at the top of the conversation, with the editor that just took focus, slid up under the top
 * bar, and the focused field pulled itself back into view against it. The page jumped up and down
 * until the keyboard settled, leaving the head filling what the keyboard left of the list and
 * the messages out of sight below it (only Back to bottom over the gap).
 *
 * While the head's title or description editor is open and the head rests at the top of the list
 * (nothing above it to scroll to), the viewport changing size keeps the head where it is instead:
 * in the same measure pass, the list's scroll offset from the bottom grows by what the viewport
 * lost (and shrinks by what it gained), so the top of the list stays put and the editor with it.
 */

/**
 * The bottom-up list's new `firstVisibleItemScrollOffset` that keeps its top still across a
 * viewport change from [previousViewportPx] to [nextViewportPx], or null to leave it: not
 * editing, a forward list (already top-anchored), the head not resting at the top of the list
 * ([headRestsAtTop]), no change, or a platform that must not move the list while the keyboard is
 * open ([ThreadImeProgrammaticViewportPolicy.SuppressWhileImeOpen]).
 */
internal fun threadTaskHeadEditAnchorScrollOffset(
    editing: Boolean,
    reverseLayout: Boolean,
    headRestsAtTop: Boolean,
    previousViewportPx: Int,
    nextViewportPx: Int,
    firstVisibleItemScrollOffset: Int,
    imeProgrammaticViewportPolicy: ThreadImeProgrammaticViewportPolicy = ThreadImeProgrammaticViewportPolicy.AllowWhileImeOpen,
): Int? {
    if (!editing || !reverseLayout || !headRestsAtTop) return null
    if (imeProgrammaticViewportPolicy == ThreadImeProgrammaticViewportPolicy.SuppressWhileImeOpen) return null
    if (previousViewportPx <= 0 || nextViewportPx <= 0 || previousViewportPx == nextViewportPx) return null
    return firstVisibleItemScrollOffset + (previousViewportPx - nextViewportPx)
}

/**
 * Whether the task head's row ([headKey]) rests at the top of the bottom-up list in its last
 * layout: laid out, with nothing older above it to scroll to.
 */
internal fun androidx.compose.foundation.lazy.LazyListState.threadTaskHeadRestsAtTop(headKey: Any): Boolean =
    !canScrollForward && layoutInfo.visibleItemsInfo.any { it.key == headKey }

/**
 * Applies [threadTaskHeadEditAnchorScrollOffset] to the thread list inside the measure pass that
 * receives the new viewport height, through `LazyListState.requestScrollToItem` (as
 * [raftThreadTailLayoutAnchor]): no coroutine, no frame where the head has already moved.
 * [editing] says whether the task head's title / description edit is open, read at measure time
 * only (opening it does not recompose the list); [headKey] is the key of the list row that holds
 * the head.
 */
@Composable
internal fun Modifier.raftThreadTaskHeadEditAnchor(
    listState: ThreadListViewport,
    editing: () -> Boolean,
    headKey: Any,
    imeProgrammaticViewportPolicy: ThreadImeProgrammaticViewportPolicy = ThreadImeProgrammaticViewportPolicy.AllowWhileImeOpen,
): Modifier {
    val currentEditing = rememberUpdatedState(editing)
    val currentPolicy = rememberUpdatedState(imeProgrammaticViewportPolicy)
    val anchor =
        remember(listState, headKey) {
            var previousViewportPx = -1
            Modifier.layout { measurable, constraints ->
                val nextViewportPx = if (constraints.hasBoundedHeight) constraints.maxHeight else -1
                val raw = listState.raw
                val offset =
                    Snapshot.withoutReadObservation {
                        if (!currentEditing.value()) {
                            null
                        } else {
                            threadTaskHeadEditAnchorScrollOffset(
                                editing = true,
                                reverseLayout = listState.reverse,
                                headRestsAtTop = raw.threadTaskHeadRestsAtTop(headKey),
                                previousViewportPx = previousViewportPx,
                                nextViewportPx = nextViewportPx,
                                firstVisibleItemScrollOffset = raw.firstVisibleItemScrollOffset,
                                imeProgrammaticViewportPolicy = currentPolicy.value,
                            )
                        }
                    }
                if (offset != null) {
                    val index = Snapshot.withoutReadObservation { raw.firstVisibleItemIndex }
                    raw.requestScrollToItem(index, offset)
                    listState.noteRawViewportWrite(ThreadViewportOwnerTag.TaskHeadEditAnchor)
                }
                previousViewportPx = nextViewportPx
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
        }
    return this.then(anchor)
}
