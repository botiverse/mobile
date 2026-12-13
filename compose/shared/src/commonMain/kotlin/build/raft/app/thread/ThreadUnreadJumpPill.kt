package build.raft.app.thread

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.raftNativeDispatchCapture
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftMessageListJumpControls
import build.raft.designsystem.components.RaftMessageListJumpPill
import build.raft.designsystem.components.RaftMessageListJumpPillDismiss
import build.raft.designsystem.components.RaftMessageListJumpPillGroup
import build.raft.designsystem.components.RaftMessageListJumpSide
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** Maximum numeric unread count shown on the floating entry-unread pill before capping at `"99+"`. */
internal const val ThreadUnreadJumpMaxCount = 99

/** Maximum list-index distance that animates smoothly on tap; farther jumps snap to the target. */
internal const val ThreadUnreadJumpAnimatedMaxDistanceItems = 15

/** Test tag on the floating `"↑ N unread"` jump pill. */
internal const val ThreadEntryUnreadJumpPillTestTag = "thread_entry_unread_jump_pill"

/** Test tag on the `✕` dismiss button joined to the floating `"↑ N unread"` jump pill. */
internal const val ThreadEntryUnreadJumpDismissTestTag = "thread_entry_unread_jump_dismiss"

private const val ThreadEntryUnreadReleaseGuardMillis = 64L
private const val ThreadEntryUnreadUnloadedFocusTimeoutMillis = 15_000L
private const val ThreadEntryUnreadPillZIndex = 5f

/**
 * Pre-read unread facts captured synchronously on conversation entry (from Home or Activity
 * in-memory snapshots) before `MarkVisibleRead` clears `unreadCount` or advances `maxReadSeq`.
 */
internal data class ThreadPreReadUnreadSeed(
    val unreadCount: Int? = null,
    val firstUnreadMessageId: String? = null,
    val serverMaxReadSeq: Long? = null,
)

/**
 * Latched pre-read unread state for one conversation visit opened at the latest message.
 * [visitGeneration] increments on every new conversation `Start` so switching conversations resets
 * UI dismissal state cleanly.
 */
internal data class ThreadEntryUnreadLatch(
    val visitGeneration: Long,
    val unreadCount: Int,
    val firstUnreadMessageId: String? = null,
    val serverMaxReadSeq: Long? = null,
)

/**
 * Combines pre-read Home and Activity snapshots on route entry.
 * Returns `(mergedSeed, initialLatch)` where `initialLatch` is non-null only when the route opened
 * at the latest message (`openedAtLatest == true`) and already knows `unreadCount > 0`.
 */
internal fun resolveInitialThreadEntryUnreadLatch(
    visitGeneration: Long,
    openedAtLatest: Boolean,
    homeSeed: ThreadPreReadUnreadSeed? = null,
    activitySeed: ThreadPreReadUnreadSeed? = null,
): Pair<ThreadPreReadUnreadSeed, ThreadEntryUnreadLatch?> {
    if (!openedAtLatest) {
        return ThreadPreReadUnreadSeed() to null
    }
    val cleanHomeFirstId = homeSeed?.firstUnreadMessageId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanActivityFirstId = activitySeed?.firstUnreadMessageId?.trim()?.takeIf { it.isNotEmpty() }
    val mergedUnreadCount = homeSeed?.unreadCount ?: activitySeed?.unreadCount
    val mergedFirstId = cleanHomeFirstId ?: cleanActivityFirstId
    val mergedMaxReadSeq = homeSeed?.serverMaxReadSeq ?: activitySeed?.serverMaxReadSeq
    val mergedSeed =
        ThreadPreReadUnreadSeed(
            unreadCount = mergedUnreadCount,
            firstUnreadMessageId = mergedFirstId,
            serverMaxReadSeq = mergedMaxReadSeq,
        )
    val latch =
        if (mergedUnreadCount != null && mergedUnreadCount > 0) {
            ThreadEntryUnreadLatch(
                visitGeneration = visitGeneration,
                unreadCount = mergedUnreadCount,
                firstUnreadMessageId = mergedFirstId,
                serverMaxReadSeq = mergedMaxReadSeq,
            )
        } else {
            null
        }
    return mergedSeed to latch
}

/**
 * Upgrades or reconciles [currentLatch] once the visit's initial canonical fetch completes, while
 * protecting pre-read state if `MarkVisibleRead` already fired on a warm cached frame.
 */
internal fun mergeThreadEntryUnreadLatchWithLandingWitness(
    visitGeneration: Long,
    openedAtLatest: Boolean,
    seed: ThreadPreReadUnreadSeed,
    currentLatch: ThreadEntryUnreadLatch?,
    witness: ThreadLandingUnreadWitness,
    landingEmpty: Boolean,
    markVisibleReadDispatched: Boolean,
): ThreadEntryUnreadLatch? {
    if (!openedAtLatest) return null
    val witnessFirstId = witness.firstUnreadMessageId?.trim()?.takeIf { it.isNotEmpty() }
    if (landingEmpty) {
        return if (markVisibleReadDispatched) currentLatch else null
    }
    if (!markVisibleReadDispatched) {
        val resolvedCount =
            when {
                witness.unreadCount != null ->
                    if (witness.truncatedWindow && seed.unreadCount != null && seed.unreadCount > witness.unreadCount) {
                        seed.unreadCount
                    } else {
                        witness.unreadCount
                    }
                else -> seed.unreadCount ?: currentLatch?.unreadCount
            }
        if (resolvedCount == null || resolvedCount <= 0) return null
        return ThreadEntryUnreadLatch(
            visitGeneration = visitGeneration,
            unreadCount = resolvedCount,
            firstUnreadMessageId = witnessFirstId ?: seed.firstUnreadMessageId ?: currentLatch?.firstUnreadMessageId,
            serverMaxReadSeq = witness.serverMaxReadSeq ?: seed.serverMaxReadSeq ?: currentLatch?.serverMaxReadSeq,
        )
    }
    // MarkVisibleRead already ran for this route (e.g. cached frame marked bottom read before the
    // background canonical fetch finished): never overwrite pre-read count/cursor with a post-read 0.
    val preservedCount = currentLatch?.unreadCount ?: seed.unreadCount ?: witness.unreadCount
    if (preservedCount == null || preservedCount <= 0) return null
    val witnessStillPreRead = (witness.unreadCount ?: 0) > 0
    return ThreadEntryUnreadLatch(
        visitGeneration = visitGeneration,
        unreadCount = preservedCount,
        firstUnreadMessageId =
            currentLatch?.firstUnreadMessageId
                ?: seed.firstUnreadMessageId
                ?: witnessFirstId?.takeIf { witnessStillPreRead },
        serverMaxReadSeq =
            currentLatch?.serverMaxReadSeq
                ?: seed.serverMaxReadSeq
                ?: witness.serverMaxReadSeq?.takeIf { witnessStillPreRead },
    )
}

/** Lightweight projection of one message in `slice.messages` for first-unread resolution. */
internal data class ThreadUnreadJumpMessageCandidate(
    val messageId: String,
    val seq: Long?,
    val unreadCountable: Boolean,
)

internal fun RaftThreadMessageItem.toThreadUnreadJumpMessageCandidate(): ThreadUnreadJumpMessageCandidate =
    ThreadUnreadJumpMessageCandidate(
        messageId = id,
        seq = seq,
        unreadCountable =
            id.isNotBlank() &&
                !hasLocalSendState() &&
                !isRetracted &&
                !hiddenForMe &&
                !isSystemMessage() &&
                !(isOwn && authorKind.equals("human", ignoreCase = true)),
    )

/** What tapping the floating `"↑ N unread"` pill does. */
internal sealed interface ThreadEntryUnreadJumpAction {
    /** Target message is currently in `slice.messages` at [messageIndex] ([messageId]). */
    data class ScrollToLoadedMessage(
        val messageId: String,
        val messageIndex: Int,
    ) : ThreadEntryUnreadJumpAction

    /** Target `firstUnreadMessageId` is older than the loaded tail window; load context & focus it. */
    data class FocusUnloadedMessage(
        val messageId: String,
    ) : ThreadEntryUnreadJumpAction
}

internal data class ThreadEntryUnreadJumpPillModel(
    val unreadCount: Int,
    val formattedCount: String,
    val action: ThreadEntryUnreadJumpAction,
)

internal data class ThreadEntryUnreadJumpDecision(
    val pill: ThreadEntryUnreadJumpPillModel? = null,
    val shouldAutoDismiss: Boolean = false,
)

/** Formats [unreadCount] for the jump pill label, capping values above 99 at `"99+"`. */
internal fun formatThreadUnreadJumpCount(unreadCount: Int): String =
    if (unreadCount > ThreadUnreadJumpMaxCount) {
        "99+"
    } else {
        unreadCount.coerceAtLeast(0).toString()
    }

/** Localized resource descriptor for the floating `"↑ N unread"` jump pill label. */
internal fun threadEntryUnreadJumpLabelDesc(unreadCount: Int): StringDesc =
    if (unreadCount <= 1) {
        Res.string.thread_jump_unread_messages_one.desc()
    } else {
        Res.string.thread_jump_unread_messages_many.format(formatThreadUnreadJumpCount(unreadCount))
    }

/** Smoothly animate when the target item is near; snap instantly when far (> 15 items away). */
internal fun shouldAnimateThreadUnreadJump(
    currentFirstVisibleItemIndex: Int,
    targetListItemIndex: Int,
): Boolean =
    targetListItemIndex >= 0 &&
        currentFirstVisibleItemIndex >= 0 &&
        abs(currentFirstVisibleItemIndex - targetListItemIndex) <= ThreadUnreadJumpAnimatedMaxDistanceItems

/**
 * Pure visibility, target, and auto-dismiss decision for the floating `"↑ N unread"` jump pill.
 *
 * - Never shows (and never prematurely auto-dismisses) before [initialBottomAnchorReady] and
 *   [visibleMessageIndexes] are ready.
 * - Shows only while the first unread message (or unread boundary) is strictly above the visible
 *   viewport (`firstUnreadIndex < visibleMessageIndexes.first`, or unloaded in an older page above).
 * - Auto-dismisses permanently for the visit as soon as the first unread message (or any item
 *   at/before the unread boundary, when all unreads are loaded) is visible in [visibleMessageIndexes].
 */
internal fun projectThreadEntryUnreadJump(
    latch: ThreadEntryUnreadLatch?,
    dismissed: Boolean,
    initialBottomAnchorReady: Boolean,
    timelineSettled: Boolean,
    messages: List<ThreadUnreadJumpMessageCandidate>,
    canLoadMoreBefore: Boolean,
    canLoadMoreAfter: Boolean,
    visibleMessageIndexes: IntRange?,
    olderMessagesLoadFailed: Boolean = false,
): ThreadEntryUnreadJumpDecision {
    if (latch == null || latch.unreadCount <= 0 || dismissed) {
        return ThreadEntryUnreadJumpDecision()
    }
    if (!initialBottomAnchorReady || visibleMessageIndexes == null || messages.isEmpty()) {
        return ThreadEntryUnreadJumpDecision()
    }
    val formattedCount = formatThreadUnreadJumpCount(latch.unreadCount)
    fun showLoaded(index: Int): ThreadEntryUnreadJumpDecision =
        ThreadEntryUnreadJumpDecision(
            pill =
                ThreadEntryUnreadJumpPillModel(
                    unreadCount = latch.unreadCount,
                    formattedCount = formattedCount,
                    action =
                        ThreadEntryUnreadJumpAction.ScrollToLoadedMessage(
                            messageId = messages[index].messageId,
                            messageIndex = index,
                        ),
                ),
        )

    // 1. Explicit firstUnreadMessageId (from Home, Activity, or pre-read landing witness).
    val explicitId = latch.firstUnreadMessageId?.trim()?.takeIf { it.isNotEmpty() }
    if (explicitId != null) {
        val loadedIndex = messages.indexOfFirst { it.messageId == explicitId }
        if (loadedIndex >= 0) {
            return if (visibleMessageIndexes.first <= loadedIndex) {
                ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
            } else {
                showLoaded(loadedIndex)
            }
        }
        if (canLoadMoreBefore) {
            val staleCachedWindow =
                !timelineSettled &&
                    latch.serverMaxReadSeq != null &&
                    messages.none { it.seq != null && it.seq > latch.serverMaxReadSeq }
            return if (staleCachedWindow) {
                ThreadEntryUnreadJumpDecision()
            } else {
                ThreadEntryUnreadJumpDecision(
                    pill =
                        ThreadEntryUnreadJumpPillModel(
                            unreadCount = latch.unreadCount,
                            formattedCount = formattedCount,
                            action = ThreadEntryUnreadJumpAction.FocusUnloadedMessage(explicitId),
                        ),
                )
            }
        }
        // `!canLoadMoreBefore` yet explicitId is absent (e.g. deleted or stale cache refreshing):
        // fall through to serverMaxReadSeq / count-from-tail resolution.
    }

    // 2. Pre-read serverMaxReadSeq (from Home's read frontier or canonical GET /api/channels/:id).
    val maxReadSeq = latch.serverMaxReadSeq
    if (maxReadSeq != null) {
        val firstUnreadIndex =
            messages.indexOfFirst { it.unreadCountable && it.seq != null && it.seq > maxReadSeq }.takeIf { it >= 0 }
                ?: messages.indexOfFirst { it.seq != null && it.seq > maxReadSeq }.takeIf { it >= 0 }
        if (firstUnreadIndex == null) {
            return if (timelineSettled && !canLoadMoreAfter) {
                ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
            } else {
                ThreadEntryUnreadJumpDecision()
            }
        }
        val oldestSeq = messages.mapNotNull { it.seq }.minOrNull()
        val truncatedBefore = canLoadMoreBefore && (oldestSeq == null || oldestSeq > maxReadSeq)
        if (!truncatedBefore) {
            return if (visibleMessageIndexes.first <= firstUnreadIndex) {
                ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
            } else {
                showLoaded(firstUnreadIndex)
            }
        }
        // Unread count exceeds the loaded tail window and firstUnreadMessageId is unknown:
        // keep showing while above/paging; tap scrolls to the oldest loaded unread at the top.
        if (olderMessagesLoadFailed && visibleMessageIndexes.first <= firstUnreadIndex) {
            return ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
        }
        return showLoaded(firstUnreadIndex)
    }

    // 3. Fallback when neither firstUnreadMessageId nor serverMaxReadSeq is present (e.g. never-read
    // conversation with `readState.kind == "absent"` and `unreadCount > 0`).
    if (!timelineSettled) {
        return ThreadEntryUnreadJumpDecision()
    }
    val countableIndexes = messages.indices.filter { index -> messages[index].unreadCountable }
    if (countableIndexes.isEmpty()) {
        return ThreadEntryUnreadJumpDecision(shouldAutoDismiss = !canLoadMoreBefore && !canLoadMoreAfter)
    }
    if (!canLoadMoreAfter && countableIndexes.size >= latch.unreadCount) {
        val firstUnreadIndex = countableIndexes[countableIndexes.size - latch.unreadCount]
        return if (visibleMessageIndexes.first <= firstUnreadIndex) {
            ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
        } else {
            showLoaded(firstUnreadIndex)
        }
    }
    if (!canLoadMoreBefore) {
        val firstUnreadIndex = countableIndexes.first()
        return if (visibleMessageIndexes.first <= firstUnreadIndex) {
            ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
        } else {
            showLoaded(firstUnreadIndex)
        }
    }
    val oldestLoadedUnreadIndex = countableIndexes.first()
    if (olderMessagesLoadFailed && visibleMessageIndexes.first <= oldestLoadedUnreadIndex) {
        return ThreadEntryUnreadJumpDecision(shouldAutoDismiss = true)
    }
    return showLoaded(oldestLoadedUnreadIndex)
}

@Stable
internal class ThreadEntryUnreadJumpContext(
    val routeActive: Boolean,
    val hostForeground: Boolean,
    val inlineSearchVisible: Boolean,
    val topObstructionInset: Dp,
    val endObstructionInset: Dp,
    val entryUnreadLatch: ThreadEntryUnreadLatch?,
    val userScrollGeneration: ThreadUserScrollGeneration,
    val longMessageCollapseController: RaftLongMessageCollapseController,
    val timelinePlacementTracker: ThreadTimelinePlacementTracker,
    val allowBottomAutoAnchorState: MutableState<Boolean>,
    val initialBottomAnchorReadyState: MutableState<Boolean>,
    val latestLocalSendBottomAnchorActiveKeyState: MutableState<String?>,
    val pendingKeyboardBottomAnchorState: MutableState<Boolean>,
    val activeFocusedMessageIdState: MutableState<String?>,
    val pendingFocusedMessageAnchorIdentityState: State<String?>,
    val focusedAnchorState: ThreadFocusedAnchorState,
    val viewportControllerMutableState: State<LazyViewportControllerState>,
    val viewportLayoutGenerationState: State<Long>,
    val dispatchViewportEvent: (LazyViewportEvent) -> Unit,
    val awaitViewportCommandSettlement: suspend (LazyViewportCommandId) -> Unit,
)

private data class ThreadEntryUnreadScrollRequest(
    val id: Int,
    val messageId: String,
    val startUserScrollGeneration: Int,
)

/**
 * Restartable leaf hosting the top message-list jump controls (`Earliest Unread Thread (N)` and the
 * `"↑ N unread"` entry-unread split pill with its joined `✕` dismiss) inside a single centered
 * [RaftMessageListJumpControls] (`side = Top`) so viewport observation, loading state, and dismissal
 * stay unified with every other message-list jump control in `raft-ui`.
 */
@Composable
internal fun BoxScope.ThreadEntryUnreadJumpOverlay(
    threadInstanceKey: String,
    renderPayload: ThreadTimelineSlice,
    renderConfig: ThreadTimelineRenderConfig,
    listState: ThreadListViewport,
    initialBottomAnchorReady: Boolean,
    shareSelectionActive: Boolean,
    shareSelectionCaptureActive: Boolean,
    earliestUnreadThread: ThreadUnreadThreadJump? = null,
    unreadThreadPill: @Composable (ThreadUnreadThreadJump) -> Unit = {},
    context: ThreadEntryUnreadJumpContext,
    onFocusUnloadedMessage: (String) -> Unit,
    diagnosticsLogger: (String) -> Unit,
) {
    val latch = context.entryUnreadLatch
    val visitKey = latch?.visitGeneration
    var dismissed by remember(threadInstanceKey, visitKey) { mutableStateOf(false) }
    var tapInFlight by remember(threadInstanceKey, visitKey) { mutableStateOf(false) }
    var loadingUnloadedTargetId by remember(threadInstanceKey, visitKey) { mutableStateOf<String?>(null) }
    var loadingUnreadCount by remember(threadInstanceKey, visitKey) { mutableIntStateOf(0) }
    var nextRequestId by remember(threadInstanceKey, visitKey) { mutableIntStateOf(0) }
    var scrollRequest by remember(threadInstanceKey, visitKey) { mutableStateOf<ThreadEntryUnreadScrollRequest?>(null) }
    var visibleMessageIndexes by remember(threadInstanceKey, visitKey) { mutableStateOf<IntRange?>(null) }

    LaunchedEffect(threadInstanceKey, visitKey, tapInFlight) {
        if (!tapInFlight) return@LaunchedEffect
        withContext(NonCancellable) {
            delay(ThreadEntryUnreadReleaseGuardMillis)
            dismissed = true
            tapInFlight = false
        }
    }

    val unloadedTargetSettled =
        loadingUnloadedTargetId?.let { targetId ->
            renderPayload.messages.any { it.id == targetId } ||
                renderPayload.originMessage?.id == targetId ||
                (!renderPayload.canLoadMoreBefore &&
                    renderPayload.status == "content" &&
                    !renderConfig.backgroundRefreshing &&
                    renderPayload.olderMessagesStatus != "loading")
        } == true
    val unloadedTargetErrored =
        loadingUnloadedTargetId != null &&
            (renderPayload.status == "error" || renderPayload.olderMessagesStatus == "error")

    LaunchedEffect(
        threadInstanceKey,
        visitKey,
        loadingUnloadedTargetId,
        unloadedTargetSettled,
        unloadedTargetErrored,
    ) {
        val targetId = loadingUnloadedTargetId ?: return@LaunchedEffect
        if (unloadedTargetSettled) {
            loadingUnloadedTargetId = null
            dismissed = true
            diagnosticsLogger("thread_entry_unread_pill result=unloaded_target_settled target=${targetId.take(8)}")
            return@LaunchedEffect
        }
        if (unloadedTargetErrored) {
            loadingUnloadedTargetId = null
            diagnosticsLogger("thread_entry_unread_pill result=unloaded_target_error target=${targetId.take(8)}")
            return@LaunchedEffect
        }
        delay(ThreadEntryUnreadUnloadedFocusTimeoutMillis)
        if (loadingUnloadedTargetId == targetId) {
            loadingUnloadedTargetId = null
            diagnosticsLogger("thread_entry_unread_pill result=unloaded_target_timeout target=${targetId.take(8)}")
        }
    }

    val currentPayloadState = rememberUpdatedState(renderPayload)
    val trackingActive = latch != null && latch.unreadCount > 0 && !dismissed
    val firstMessageListItemIndex = renderPayload.firstMessageListItemIndex()
    val messageCount = renderPayload.messages.size

    LaunchedEffect(
        threadInstanceKey,
        visitKey,
        trackingActive,
        initialBottomAnchorReady,
        messageCount,
        firstMessageListItemIndex,
    ) {
        if (!trackingActive || !initialBottomAnchorReady || messageCount <= 0) {
            if (visibleMessageIndexes != null) visibleMessageIndexes = null
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            threadVisibleMessageIndexRange(
                rows = info.visibleItemsInfo.map { item -> ThreadJumpVisibleRow(item.index, item.offset, item.size) },
                viewportStart = info.viewportStartOffset,
                viewportEnd = info.viewportEndOffset,
                firstMessageListItemIndex = firstMessageListItemIndex,
                messageCount = messageCount,
            )
        }
            .distinctUntilChanged()
            .collect { range ->
                if (range != visibleMessageIndexes) visibleMessageIndexes = range
            }
    }

    ThreadListScrollOwnerEffect(listState, threadInstanceKey, scrollRequest?.id) {
        val request = scrollRequest ?: return@ThreadListScrollOwnerEffect
        listState.awaitThreadMessagesLayoutFrame()
        if (!ownerLive() || listState.isScrollInProgress) return@ThreadListScrollOwnerEffect
        if (context.userScrollGeneration.value != request.startUserScrollGeneration) return@ThreadListScrollOwnerEffect
        val targetIndex = currentPayloadState.value.threadMessageListItemIndex(request.messageId)
        if (targetIndex < 0 || !listState.canScrollToThreadItem(targetIndex)) return@ThreadListScrollOwnerEffect

        context.longMessageCollapseController.autoExpand(request.messageId)
        val animate = shouldAnimateThreadUnreadJump(listState.firstVisibleItemIndex, targetIndex)
        val targetAnchor = LazyViewportAnchorTarget.Message(request.messageId)
        if (animate) {
            listState.noteViewportOwner(ThreadViewportOwnerTag.JumpPill)
            listState.animateThreadItemToFocusedTop(targetIndex) {
                ownerLive() && context.userScrollGeneration.value == request.startUserScrollGeneration
            }
            if (!ownerLive()) return@ThreadListScrollOwnerEffect
            if (
                context.userScrollGeneration.value == request.startUserScrollGeneration &&
                !listState.isScrollInProgress
            ) {
                val settledOffset = listState.focusedAnchorTargetOffset(targetIndex) ?: 0
                context.dispatchViewportEvent(
                    LazyViewportEvent.Anchor(
                        target = targetAnchor,
                        offset = settledOffset,
                        layoutGeneration = context.viewportLayoutGenerationState.value,
                        placement = LazyViewportAnchorPlacement.ExactOffset,
                        fallback = LazyViewportAnchorFallback.Free,
                    )
                )
                context.viewportControllerMutableState.value.pendingCommand?.id?.let { commandId ->
                    context.awaitViewportCommandSettlement(commandId)
                }
                context.dispatchViewportEvent(
                    LazyViewportEvent.LockAnchorOffset(
                        target = targetAnchor,
                        offset = settledOffset,
                        layoutGeneration = context.viewportLayoutGenerationState.value,
                    )
                )
                val rawInfo = listState.raw.layoutInfo
                context.timelinePlacementTracker.place(
                    messageId = request.messageId,
                    placement = LazyViewportAnchorPlacement.Focused,
                    userScrollGeneration = request.startUserScrollGeneration,
                    viewportHeightPx = rawInfo.usableViewportHeightPx(),
                    viewportWidthPx = rawInfo.viewportSize.width,
                )
                context.activeFocusedMessageIdState.value = request.messageId
            }
        } else {
            listState.noteDispatchOwner(ThreadViewportOwnerTag.JumpPill)
            context.dispatchViewportEvent(
                LazyViewportEvent.Anchor(
                    target = targetAnchor,
                    offset = 0,
                    layoutGeneration = context.viewportLayoutGenerationState.value,
                    placement = LazyViewportAnchorPlacement.Focused,
                    fallback = LazyViewportAnchorFallback.Free,
                )
            )
            context.viewportControllerMutableState.value.pendingCommand?.id?.let { commandId ->
                context.awaitViewportCommandSettlement(commandId)
            }
            if (!ownerLive()) return@ThreadListScrollOwnerEffect
            val settledOffset = listState.focusedAnchorTargetOffset(targetIndex)
            if (
                settledOffset != null &&
                context.userScrollGeneration.value == request.startUserScrollGeneration &&
                !listState.isScrollInProgress
            ) {
                context.dispatchViewportEvent(
                    LazyViewportEvent.LockAnchorOffset(
                        target = targetAnchor,
                        offset = settledOffset,
                        layoutGeneration = context.viewportLayoutGenerationState.value,
                    )
                )
                val rawInfo = listState.raw.layoutInfo
                context.timelinePlacementTracker.place(
                    messageId = request.messageId,
                    placement = LazyViewportAnchorPlacement.Focused,
                    userScrollGeneration = request.startUserScrollGeneration,
                    viewportHeightPx = rawInfo.usableViewportHeightPx(),
                    viewportWidthPx = rawInfo.viewportSize.width,
                )
                context.activeFocusedMessageIdState.value = request.messageId
            }
        }
    }

    val candidates =
        remember(renderPayload.messages) {
            renderPayload.messages.map { it.toThreadUnreadJumpMessageCandidate() }
        }
    val timelineSettled =
        renderPayload.status == "content" &&
            !renderConfig.backgroundRefreshing &&
            !renderPayload.durableLastKnown
    val decision =
        projectThreadEntryUnreadJump(
            latch = latch,
            dismissed = dismissed,
            initialBottomAnchorReady = initialBottomAnchorReady,
            timelineSettled = timelineSettled,
            messages = candidates,
            canLoadMoreBefore = renderPayload.canLoadMoreBefore,
            canLoadMoreAfter = renderPayload.canLoadMoreAfter,
            visibleMessageIndexes = visibleMessageIndexes,
            olderMessagesLoadFailed = renderPayload.olderMessagesStatus == "error",
        )

    LaunchedEffect(threadInstanceKey, visitKey, decision.shouldAutoDismiss, loadingUnloadedTargetId) {
        if (decision.shouldAutoDismiss && !dismissed && !tapInFlight && loadingUnloadedTargetId == null) {
            dismissed = true
            diagnosticsLogger("thread_entry_unread_pill result=auto_dismissed count=${latch?.unreadCount ?: 0}")
        }
    }

    val pill = decision.pill
    val isLoadingUnloaded = loadingUnloadedTargetId != null && !dismissed
    val showEntryPill =
        (pill != null || isLoadingUnloaded) &&
            context.routeActive &&
            context.hostForeground &&
            !context.inlineSearchVisible &&
            !shareSelectionActive &&
            !shareSelectionCaptureActive
    val showEarliestThread = earliestUnreadThread != null && !shareSelectionCaptureActive
    if (!showEntryPill && !showEarliestThread) return

    RaftMessageListJumpControls(
        modifier =
            Modifier
                .align(Alignment.TopCenter)
                .raftSafeAreaHorizontalPadding()
                .padding(top = context.topObstructionInset, end = context.endObstructionInset)
                .zIndex(ThreadEntryUnreadPillZIndex)
                .raftNativeDispatchCapture(),
        side = RaftMessageListJumpSide.Top,
    ) {
        if (showEarliestThread && earliestUnreadThread != null) {
            unreadThreadPill(earliestUnreadThread)
        }
        if (showEntryPill) {
            val displayCount = pill?.unreadCount ?: loadingUnreadCount.coerceAtLeast(1)
            RaftMessageListJumpPillGroup {
                RaftMessageListJumpPill(
                    text =
                        if (isLoadingUnloaded) {
                            stringResource(Res.string.thread_jump_latest_loading)
                        } else {
                            threadEntryUnreadJumpLabelDesc(displayCount).localized()
                        },
                    icon = RaftGlyph.ArrowUp,
                    busy = isLoadingUnloaded,
                    modifier = Modifier.testTag(ThreadEntryUnreadJumpPillTestTag),
                    onClick = {
                        val activePill = pill ?: return@RaftMessageListJumpPill
                        if (tapInFlight || isLoadingUnloaded || dismissed) return@RaftMessageListJumpPill
                        listState.noteUserNavigation()
                        context.timelinePlacementTracker.clear()
                        val retiredFocused =
                            focusedAnchorIdentityForViewportReplacement(
                                pendingIdentity = context.pendingFocusedMessageAnchorIdentityState.value,
                                sessionIdentity = context.focusedAnchorState.focusedAnchorSessionIdentity,
                            )
                        if (retiredFocused != null) {
                            context.focusedAnchorState.scrollInterruptedFocusedMessageAnchorIdentity = retiredFocused
                            context.activeFocusedMessageIdState.value = null
                        }
                        context.latestLocalSendBottomAnchorActiveKeyState.value = null
                        context.pendingKeyboardBottomAnchorState.value = false
                        context.allowBottomAutoAnchorState.value = false
                        context.initialBottomAnchorReadyState.value = true
                        context.userScrollGeneration.value += 1
                        when (val action = activePill.action) {
                            is ThreadEntryUnreadJumpAction.ScrollToLoadedMessage -> {
                                tapInFlight = true
                                val reqId = nextRequestId + 1
                                nextRequestId = reqId
                                diagnosticsLogger(
                                    "thread_entry_unread_pill_click mode=loaded count=${activePill.unreadCount} " +
                                        "target=${action.messageId.take(8)} index=${action.messageIndex}"
                                )
                                scrollRequest =
                                    ThreadEntryUnreadScrollRequest(
                                        id = reqId,
                                        messageId = action.messageId,
                                        startUserScrollGeneration = context.userScrollGeneration.value,
                                    )
                            }
                            is ThreadEntryUnreadJumpAction.FocusUnloadedMessage -> {
                                loadingUnreadCount = activePill.unreadCount
                                loadingUnloadedTargetId = action.messageId
                                diagnosticsLogger(
                                    "thread_entry_unread_pill_click mode=focus_unloaded count=${activePill.unreadCount} " +
                                        "target=${action.messageId.take(8)}"
                                )
                                onFocusUnloadedMessage(action.messageId)
                            }
                        }
                    },
                )
                RaftMessageListJumpPillDismiss(
                    label = stringResource(Res.string.thread_jump_unread_thread_dismiss),
                    modifier = Modifier.testTag(ThreadEntryUnreadJumpDismissTestTag),
                    onClick = {
                        loadingUnloadedTargetId = null
                        tapInFlight = false
                        dismissed = true
                        diagnosticsLogger("thread_entry_unread_pill result=dismissed count=$displayCount")
                    },
                )
            }
        }
    }
}

/**
 * Smoothly scrolls [targetIndex] to the top of the forward viewport (`offset == 0`) through
 * [ThreadListViewport.animateScrollBy], avoiding the bottom-then-snap jump that raw reversed
 * `animateScrollToItem` produces for interior indices (`targetIndex > 0`).
 */
private suspend fun ThreadListViewport.animateThreadItemToFocusedTop(
    targetIndex: Int,
    commandStillCurrent: () -> Boolean,
) {
    if (!commandStillCurrent()) return
    val info = layoutInfo
    val existing = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
    if (existing != null) {
        val delta = existing.offset
        if (delta != 0 && ((delta > 0 && canScrollForward) || (delta < 0 && canScrollBackward))) {
            animateScrollBy(delta.toFloat())
        }
        return
    }
    val visible = info.visibleItemsInfo
    if (visible.isNotEmpty()) {
        val avgSize = (visible.sumOf { it.size } / visible.size).coerceAtLeast(1)
        val spacing = info.mainAxisItemSpacing.coerceAtLeast(0)
        val avgStep = avgSize + spacing
        val firstVisible = visible.first()
        val lastVisible = visible.last()
        val estimatedDelta =
            when {
                targetIndex < firstVisible.index ->
                    firstVisible.offset - (firstVisible.index - targetIndex) * avgStep
                targetIndex > lastVisible.index ->
                    lastVisible.offset + lastVisible.size + spacing + (targetIndex - lastVisible.index - 1) * avgStep
                else -> 0
            }
        if ((estimatedDelta < 0 && canScrollBackward) || (estimatedDelta > 0 && canScrollForward)) {
            animateScrollBy(estimatedDelta.toFloat())
        }
    }
    if (!commandStillCurrent()) return
    val landed = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
    if (landed != null) {
        val fineDelta = landed.offset
        if (fineDelta != 0 && ((fineDelta > 0 && canScrollForward) || (fineDelta < 0 && canScrollBackward))) {
            animateScrollBy(fineDelta.toFloat())
        }
    } else {
        scrollThreadItemToFocusedViewport(targetIndex, commandStillCurrent = commandStillCurrent)
    }
}
