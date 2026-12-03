package build.raft.messagesync.core

/**
 * Pure-common Unified Single Loading State Arbiter (Unified Message Sync Engine RFC v9 §5).
 *
 * Unifies all four thread loading surfaces:
 * - [ThreadUnifiedLoadingSlot.Origin]: parent message `"Refreshing original message…"` placeholder
 * - [ThreadUnifiedLoadingSlot.ReplySkeleton]: empty-timeline reply loading skeleton
 * - [ThreadUnifiedLoadingSlot.Older]: top/older boundary loading indicator
 * - [ThreadUnifiedLoadingSlot.Newer]: bottom/newer boundary loading indicator
 *
 * Invariants when `mobile_unified_message_store_v0` is ON:
 * - Local facts/previews covering `knownReplyCount` -> `visibleLoadingPlaceholderCount == 0`.
 * - True cold miss (no local parent or replies) -> `visibleLoadingPlaceholderCount <= 1` (NEVER 2 or 3).
 */
enum class ThreadUnifiedLoadingSlot(val wire: String) {
    Origin("origin"),
    ReplySkeleton("reply_skeleton"),
    Older("older"),
    Newer("newer"),
    ;

    companion object {
        fun fromWire(value: String?): ThreadUnifiedLoadingSlot? =
            entries.firstOrNull { it.wire == value }
    }
}

data class ThreadUnifiedLoadingDecision(
    val activeSlot: ThreadUnifiedLoadingSlot?,
    val showOriginLoadingPlaceholder: Boolean,
    val showReplyLoadingSkeleton: Boolean,
    val showOlderLoadingIndicator: Boolean,
    val showNewerLoadingIndicator: Boolean,
    val visibleLoadingPlaceholderCount: Int,
)

/**
 * Pure single-loader arbiter unifying `originStatus`, `replyLoadingSkeleton`, `older`, and `newer`.
 * When [unifiedMessageStoreEnabled] is false, reproduces legacy `#390` boundary arbitration
 * (Older vs Newer only; Origin and ReplySkeleton render independently).
 */
fun resolveThreadUnifiedLoadingState(
    unifiedMessageStoreEnabled: Boolean,
    silentFirstFrameCalibration: Boolean,
    originLoading: Boolean,
    replySkeletonLoading: Boolean,
    olderLoading: Boolean,
    newerLoading: Boolean,
    previousActiveSlot: ThreadUnifiedLoadingSlot? = null,
): ThreadUnifiedLoadingDecision {
    if (!unifiedMessageStoreEnabled) {
        val effectiveNewer = newerLoading && !replySkeletonLoading
        val previousBoundary =
            when (previousActiveSlot) {
                ThreadUnifiedLoadingSlot.Older,
                ThreadUnifiedLoadingSlot.Newer,
                -> previousActiveSlot
                else -> null
            }
        val boundarySlot =
            when {
                olderLoading && effectiveNewer -> previousBoundary ?: ThreadUnifiedLoadingSlot.Older
                olderLoading -> ThreadUnifiedLoadingSlot.Older
                effectiveNewer -> ThreadUnifiedLoadingSlot.Newer
                else -> null
            }
        val showOrigin = originLoading
        val showSkeleton = replySkeletonLoading
        val showOlder = olderLoading && boundarySlot == ThreadUnifiedLoadingSlot.Older
        val showNewer = effectiveNewer && boundarySlot == ThreadUnifiedLoadingSlot.Newer
        val activeSlot =
            when {
                showOlder -> ThreadUnifiedLoadingSlot.Older
                showNewer -> ThreadUnifiedLoadingSlot.Newer
                showSkeleton -> ThreadUnifiedLoadingSlot.ReplySkeleton
                showOrigin -> ThreadUnifiedLoadingSlot.Origin
                else -> null
            }
        val visibleCount =
            (if (showOrigin) 1 else 0) +
                (if (showSkeleton) 1 else 0) +
                (if (showOlder) 1 else 0) +
                (if (showNewer) 1 else 0)
        return ThreadUnifiedLoadingDecision(
            activeSlot = activeSlot,
            showOriginLoadingPlaceholder = showOrigin,
            showReplyLoadingSkeleton = showSkeleton,
            showOlderLoadingIndicator = showOlder,
            showNewerLoadingIndicator = showNewer,
            visibleLoadingPlaceholderCount = visibleCount,
        )
    }

    // Unified Message Sync Engine ON:
    // 1. Silent background calibration: local content covers known replies -> 0 loaders.
    if (silentFirstFrameCalibration && !originLoading && !replySkeletonLoading) {
        return ThreadUnifiedLoadingDecision(
            activeSlot = null,
            showOriginLoadingPlaceholder = false,
            showReplyLoadingSkeleton = false,
            showOlderLoadingIndicator = false,
            showNewerLoadingIndicator = false,
            visibleLoadingPlaceholderCount = 0,
        )
    }

    // 2. Arbitrate strictly to AT MOST ONE visible loading placeholder (<= 1).
    val effectiveNewer = newerLoading && !replySkeletonLoading
    val previousStillLoading =
        when (previousActiveSlot) {
            ThreadUnifiedLoadingSlot.Origin -> originLoading && !replySkeletonLoading
            ThreadUnifiedLoadingSlot.ReplySkeleton -> replySkeletonLoading
            ThreadUnifiedLoadingSlot.Older -> olderLoading && !replySkeletonLoading
            ThreadUnifiedLoadingSlot.Newer -> effectiveNewer
            null -> false
        }
    val chosenSlot =
        when {
            replySkeletonLoading -> ThreadUnifiedLoadingSlot.ReplySkeleton
            previousStillLoading -> previousActiveSlot
            olderLoading -> ThreadUnifiedLoadingSlot.Older
            effectiveNewer -> ThreadUnifiedLoadingSlot.Newer
            originLoading -> ThreadUnifiedLoadingSlot.Origin
            else -> null
        }

    return ThreadUnifiedLoadingDecision(
        activeSlot = chosenSlot,
        showOriginLoadingPlaceholder = chosenSlot == ThreadUnifiedLoadingSlot.Origin,
        showReplyLoadingSkeleton = chosenSlot == ThreadUnifiedLoadingSlot.ReplySkeleton,
        showOlderLoadingIndicator = chosenSlot == ThreadUnifiedLoadingSlot.Older,
        showNewerLoadingIndicator = chosenSlot == ThreadUnifiedLoadingSlot.Newer,
        visibleLoadingPlaceholderCount = if (chosenSlot != null) 1 else 0,
    )
}
