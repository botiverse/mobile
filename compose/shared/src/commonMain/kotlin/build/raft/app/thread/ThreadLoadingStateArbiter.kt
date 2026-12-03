package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import build.raft.messagesync.core.ThreadUnifiedLoadingDecision as CoreThreadUnifiedLoadingDecision
import build.raft.messagesync.core.ThreadUnifiedLoadingSlot as CoreThreadUnifiedLoadingSlot
import build.raft.messagesync.core.resolveThreadUnifiedLoadingState as coreResolveThreadUnifiedLoadingState
import build.raft.messagesync.core.shouldUseSilentFirstFrameCalibration as coreShouldUseSilentFirstFrameCalibration

internal typealias ThreadUnifiedLoadingSlot = CoreThreadUnifiedLoadingSlot
internal typealias ThreadUnifiedLoadingDecision = CoreThreadUnifiedLoadingDecision

/** Maps back to [ThreadBoundaryLoadingSlot] for existing boundary row rendering helpers. */
internal val ThreadUnifiedLoadingDecision.visibleBoundaryLoadingSlot: ThreadBoundaryLoadingSlot?
    get() = when {
        showOlderLoadingIndicator -> ThreadBoundaryLoadingSlot.Older
        showNewerLoadingIndicator -> ThreadBoundaryLoadingSlot.Newer
        else -> null
    }

internal fun shouldUseSilentFirstFrameCalibration(
    unifiedMessageStoreEnabled: Boolean,
    durableLastKnown: Boolean,
    durableReachedOldest: Boolean,
    mainLoadFailed: Boolean,
    localReplyCount: Int,
    knownReplyCount: Int?,
    hasTruncatedLocalReply: Boolean,
    originReady: Boolean,
    focusedAtLatestReply: Boolean = false,
): Boolean =
    coreShouldUseSilentFirstFrameCalibration(
        unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
        durableLastKnown = durableLastKnown,
        durableReachedOldest = durableReachedOldest,
        mainLoadFailed = mainLoadFailed,
        localReplyCount = localReplyCount,
        knownReplyCount = knownReplyCount,
        hasTruncatedLocalReply = hasTruncatedLocalReply,
        originReady = originReady,
        focusedAtLatestReply = focusedAtLatestReply,
    )

internal fun resolveThreadUnifiedLoadingState(
    unifiedMessageStoreEnabled: Boolean,
    silentFirstFrameCalibration: Boolean,
    originLoading: Boolean,
    replySkeletonLoading: Boolean,
    olderLoading: Boolean,
    newerLoading: Boolean,
    previousActiveSlot: ThreadUnifiedLoadingSlot? = null,
): ThreadUnifiedLoadingDecision =
    coreResolveThreadUnifiedLoadingState(
        unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
        silentFirstFrameCalibration = silentFirstFrameCalibration,
        originLoading = originLoading,
        replySkeletonLoading = replySkeletonLoading,
        olderLoading = olderLoading,
        newerLoading = newerLoading,
        previousActiveSlot = previousActiveSlot,
    )

private class ThreadUnifiedLoadingSlotHolder {
    var activeSlot: ThreadUnifiedLoadingSlot? = null
}

/**
 * Remembers the active unified loading slot per [threadInstanceKey] so switching conversations
 * resets arbitration state and staggered transitions never flicker between slots.
 */
@Composable
internal fun rememberThreadUnifiedLoadingDecision(
    threadInstanceKey: String,
    unifiedMessageStoreEnabled: Boolean,
    silentFirstFrameCalibration: Boolean,
    originLoading: Boolean,
    replySkeletonLoading: Boolean,
    olderLoading: Boolean,
    newerLoading: Boolean,
): ThreadUnifiedLoadingDecision {
    val holder = remember(threadInstanceKey) { ThreadUnifiedLoadingSlotHolder() }
    val decision =
        resolveThreadUnifiedLoadingState(
            unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
            silentFirstFrameCalibration = silentFirstFrameCalibration,
            originLoading = originLoading,
            replySkeletonLoading = replySkeletonLoading,
            olderLoading = olderLoading,
            newerLoading = newerLoading,
            previousActiveSlot = holder.activeSlot,
        )
    SideEffect {
        holder.activeSlot = decision.activeSlot
    }
    return decision
}
