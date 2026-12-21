package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember

/**
 * Whether a conversation opened on one of its messages follows its newest messages from now on
 * (#wg-mobile-sync:#582, web slock#19649), judged as one arrives: the focus request is over
 * ([focusSettled]), nobody scrolled since ([userScrolledSinceFocus]), the view is still the one it placed
 * ([intent] anchored on [focusedMessageId]), the list rested on its end before the message came
 * ([restedOnListEnd]) and that end was the conversation's ([endWasNewest]). Until something arrives the linked
 * message keeps its place.
 */
internal fun threadFocusFollowsNewest(
    focusedMessageId: String?,
    focusSettled: Boolean,
    userScrolledSinceFocus: Boolean,
    scrollInProgress: Boolean,
    intent: LazyViewportIntent,
    restedOnListEnd: Boolean,
    endWasNewest: Boolean,
    newerPagePending: Boolean,
): Boolean {
    val messageId = focusedMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (!focusSettled || userScrolledSinceFocus || scrollInProgress) return false
    if (!endWasNewest || newerPagePending || !restedOnListEnd) return false
    return (intent as? LazyViewportIntent.Anchored)?.target == LazyViewportAnchorTarget.Message(messageId)
}

/** The end of the list in the last applied composition (written only from the effect below). */
private class ThreadFocusedTailSeen(
    var newestMessageId: String?,
    var canLoadMoreAfter: Boolean,
)

/**
 * Hands the viewport of a conversation opened on its newest message to [LazyViewportIntent.FollowingLatest] when a
 * message arrives ([threadFocusFollowsNewest]). Before the layout that adds the message, as the list's typing line
 * does, so [listState] still tells where the reader rested and the reading anchor does not put the old place back.
 */
@Composable
@NonRestartableComposable
internal fun ThreadFocusedTailFollowEffect(
    threadInstanceKey: String,
    renderPayload: ThreadTimelineSlice,
    listState: ThreadListViewport,
    controllerState: State<LazyViewportControllerState>,
    focusedAnchorState: ThreadFocusedAnchorState,
    userScrollGeneration: ThreadUserScrollGeneration,
    sparseTopAnchoredState: State<Boolean>,
    newerPageCycleActive: Boolean,
    dispatchViewportEvent: (LazyViewportEvent) -> Unit,
    diagnosticsLogger: (String) -> Unit,
) {
    val newestMessageId = renderPayload.messages.lastOrNull()?.id
    val seen =
        remember(threadInstanceKey) {
            ThreadFocusedTailSeen(newestMessageId = newestMessageId, canLoadMoreAfter = renderPayload.canLoadMoreAfter)
        }
    SideEffect {
        val previousNewestId = seen.newestMessageId
        val endWasNewest = !seen.canLoadMoreAfter
        seen.newestMessageId = newestMessageId
        seen.canLoadMoreAfter = renderPayload.canLoadMoreAfter
        if (previousNewestId == null || newestMessageId == null || newestMessageId == previousNewestId) return@SideEffect
        val focusedMessageId = renderPayload.focusedMessageId ?: return@SideEffect
        // Another window of the conversation is no arrival.
        if (renderPayload.messages.none { it.id == previousNewestId }) return@SideEffect
        val identity = focusedMessageAnchorIdentity(focusedMessageId, renderPayload.focusedMessageRequestNonce)
        val follows =
            threadFocusFollowsNewest(
                focusedMessageId = focusedMessageId,
                focusSettled =
                    focusedAnchorState.consumedFocusedMessageAnchorIdentity == identity &&
                        focusedAnchorState.scrollInterruptedFocusedMessageAnchorIdentity != identity,
                userScrolledSinceFocus =
                    focusedAnchorState.focusedAnchorStartUserScrollGeneration != userScrollGeneration.value,
                scrollInProgress = listState.isScrollInProgress,
                intent = controllerState.value.intent,
                restedOnListEnd = listState.restsOnListEnd(allowSparseTopFit = sparseTopAnchoredState.value),
                endWasNewest = endWasNewest,
                newerPagePending = renderPayload.canLoadMoreAfter || newerPageCycleActive,
            )
        if (follows) {
            diagnosticsLogger("thread_focused_tail_follow key=$threadInstanceKey focused=$focusedMessageId newest=$newestMessageId")
            listState.noteDispatchOwner(ThreadViewportOwnerTag.FocusedTailFollow)
            dispatchViewportEvent(LazyViewportEvent.FollowLatest(canOverrideUserDragging = false))
        }
    }
}
