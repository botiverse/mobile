package build.raft.messagesync.core

/**
 * Pure-common Segment / Gap algebra, server-authoritative history cutoff boundary, and
 * `knownReplyCount` soft-hint calibration rules (Unified Message Sync Engine RFC v9 §1.1 & §7).
 */

/** A server-proven contiguous seq segment `[lowSeq, highSeq]`. */
data class SyncMessageSegment(
    val lowSeq: Long,
    val highSeq: Long,
    val reachesOldest: Boolean,
    val headAtVerify: Boolean,
)

/** Direction of a `GET /api/messages/channel/:id` page request. */
enum class MessageWindowDirection(val wire: String) {
    Latest("latest"),
    Before("before"),
    After("after"),
    Context("context"),
    ByActivity("by-activity"),
}

/** Server `messageWindow` proof + history-paywall metadata. */
data class MessageWindowProof(
    val direction: MessageWindowDirection,
    val coveredAfterSeq: Long?,
    val coveredThroughSeq: Long?,
    val completeThroughLatest: Boolean,
    val historyLimited: Boolean,
    /** Server-returned ISO-8601 history cutoff timestamp; NEVER derived from device local clock. */
    val serverHistoryCutoffIso: String? = null,
)

/**
 * Evaluates a server `messageWindow` into a proven [SyncMessageSegment] (or null for windows that
 * never prove contiguity, such as `by-activity` or `context`).
 *
 * Invariants (RFC v9 §1.1 & §7):
 * - `reachesOldest` is true ONLY when `coveredAfterSeq == 0L && !historyLimited`.
 *   Free-plan `historyLimited == true` NEVER sets `reachesOldest = true`.
 * - `headAtVerify` is true ONLY when `direction == Latest && completeThroughLatest`.
 */
fun evaluateMessageWindowSegment(proof: MessageWindowProof): SyncMessageSegment? {
    if (proof.direction == MessageWindowDirection.ByActivity || proof.direction == MessageWindowDirection.Context) {
        return null
    }
    val afterSeq = proof.coveredAfterSeq ?: return null
    val throughSeq = proof.coveredThroughSeq ?: return null
    if (throughSeq < afterSeq) return null
    val lowSeq = if (afterSeq == 0L) 1L.coerceAtMost(throughSeq) else afterSeq + 1L
    if (lowSeq > throughSeq) return null
    val reachesOldest = afterSeq == 0L && !proof.historyLimited
    val headAtVerify = proof.direction == MessageWindowDirection.Latest && proof.completeThroughLatest
    return SyncMessageSegment(
        lowSeq = lowSeq,
        highSeq = throughSeq,
        reachesOldest = reachesOldest,
        headAtVerify = headAtVerify,
    )
}

/**
 * Evaluates whether a cached message timestamp falls strictly behind the server's history-window
 * cutoff (RFC v9 §7).
 *
 * Strictly compares server-returned ISO timestamps and NEVER consults the device's local clock.
 * Returns `false` when [historyLimited] is false or when either timestamp is absent/unparseable.
 */
fun isMessageBehindServerHistoryCutoff(
    messageCreatedAtIso: String?,
    historyLimited: Boolean,
    serverHistoryCutoffIso: String?,
): Boolean {
    if (!historyLimited) return false
    val cutoffMs = parseIso8601EpochMillisOrNull(serverHistoryCutoffIso) ?: return false
    val messageMs = parseIso8601EpochMillisOrNull(messageCreatedAtIso) ?: return false
    return messageMs < cutoffMs
}

/**
 * RFC v9 §1.1 & §5 soft-hint first-frame UI calibration predicate:
 * Returns true when local non-truncated facts/previews already cover the known thread replies
 * (or the focused latest reply) and the parent message is already displayed, so first-frame
 * background network calibration runs silently with ZERO visible loading placeholders.
 *
 * CRITICAL:
 * - UI-only; NEVER writes `messageSegmentEntity.reachesOldest`.
 * - NEVER skips background network calibration (including unfollowed threads).
 */
fun shouldUseSilentFirstFrameCalibration(
    unifiedMessageStoreEnabled: Boolean,
    durableLastKnown: Boolean,
    durableReachedOldest: Boolean,
    mainLoadFailed: Boolean,
    localReplyCount: Int,
    knownReplyCount: Int?,
    hasTruncatedLocalReply: Boolean,
    originReady: Boolean,
    focusedAtLatestReply: Boolean = false,
): Boolean {
    if (!unifiedMessageStoreEnabled || !durableLastKnown || mainLoadFailed || !originReady) return false
    if (durableReachedOldest) return true
    if (localReplyCount <= 0 || hasTruncatedLocalReply) return false
    if (knownReplyCount != null && knownReplyCount > 0 && localReplyCount >= knownReplyCount) return true
    if (focusedAtLatestReply) return true
    return false
}
