package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

/**
 * Source authority tier for a thread parent's inline reply-preview projection (`#raft-architecture:#87`).
 *
 * Strict ordering invariant:
 * - Lower authority NEVER overwrites higher authority (`LocalChildSynthesized < LocalCache < Authoritative`).
 * - Within the same authority tier, unordered updates advance monotonically by server count, watermark,
 *   and content version and NEVER regress.
 */
@RaftCoreInternalApi
enum class ThreadReplyProjectionAuthority(val rank: Int) {
    /** Synthesized from local child-thread `messageEntity` / `messagePreviewEntity` rows. */
    LocalChildSynthesized(1),

    /** Seeded from durable `RaftThreadReplyWindowCache` (`threadReplySummaryEntity`). */
    LocalCache(2),

    /** Server-confirmed summary (`threadSummariesByParentMessageId` or `/channels/:id/threads`) or live frame. */
    Authoritative(3),
}

/**
 * Normalized per-parent thread reply projection owned by [SyncCoreThreadRepliesStore].
 */
@RaftCoreInternalApi
data class ThreadReplyScopeProjection(
    val identity: ThreadRepliesScopeIdentity,
    val model: ThreadRepliesReadModel,
    val authority: ThreadReplyProjectionAuthority,
    /**
     * Highest `replyCount` for which an authoritative server summary (or contiguous live advance on
     * top of one) confirmed the full latest-N window — including legitimate empty windows
     * (system-only threads, `replies.isEmpty()`) and short windows (`replies.size < min(replyCount, limit)`
     * due to retraction or viewer `hiddenForMe`).
     *
     * `null` for local cache, local child-thread synthesis, and unconfirmed provisional live frames
     * with `replyCount > 1`.
     */
    val authoritativeConfirmedReplyCount: Int? = null,
    val revision: Long = 0L,
)

/**
 * Parent-message expectation supplied by a timeline surface to [planMissingReplyHydration].
 */
@RaftCoreInternalApi
data class ThreadReplyHydrationExpectation(
    val parentMessageId: String,
    val expectedReplyCount: Int,
    val hasLocalSendState: Boolean = false,
    val unreadReplyCount: Int = 0,
    val isUnreadJumpTarget: Boolean = false,
)

@RaftCoreInternalApi const val DEFAULT_REPLY_HYDRATION_BATCH_SIZE: Int = 50

private val ReplyHydrationBackoffScheduleMillis = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)

/** Bounded exponential backoff for failed targeted reply-summary hydration batches. */
@RaftCoreInternalApi
fun nextReplyHydrationBackoffMillis(consecutiveFailures: Int): Long {
    val index = (consecutiveFailures - 1).coerceIn(0, ReplyHydrationBackoffScheduleMillis.lastIndex)
    return ReplyHydrationBackoffScheduleMillis[index]
}

internal fun replyPreviewContentVersionMillis(reply: ReplyPreview): Long =
    parseRaftTimestampEpochMillisOrNull(reply.updatedAt ?: reply.createdAt) ?: 0L

/**
 * Whether [incoming] carries content that should replace [existing]'s (web `replacesReplyContent`):
 * a newer content timestamp, or the same version where only [existing] was truncated.
 */
@RaftCoreInternalApi
fun replacesReplyPreviewContent(incoming: ReplyPreview, existing: ReplyPreview): Boolean {
    val incomingVersion = replyPreviewContentVersionMillis(incoming)
    val existingVersion = replyPreviewContentVersionMillis(existing)
    if (incomingVersion != existingVersion) return incomingVersion > existingVersion
    return existing.truncated == true && incoming.truncated != true
}

/**
 * Preserves accepted live reply edits and full (non-truncated) copies when a delayed HTTP snapshot
 * carries an older or cut copy of the same `(messageId, seq)` reply (web `retainNewerThreadReplyContent`).
 */
@RaftCoreInternalApi
fun ThreadRepliesReadModel.retainNewerReplyContentFrom(
    current: ThreadRepliesReadModel?,
): ThreadRepliesReadModel {
    if (current == null || replies.isEmpty() || current.replies.isEmpty()) return this
    var changed = false
    val mergedReplies =
        replies.map { reply ->
            val existing =
                current.replies.firstOrNull { old ->
                    old.messageId == reply.messageId && old.seq == reply.seq
                }
            if (existing == null || !replacesReplyPreviewContent(existing, reply)) {
                reply
            } else {
                changed = true
                reply.copy(
                    content = existing.content,
                    updatedAt = existing.updatedAt,
                    truncated = if (existing.truncated == true) true else null,
                    attachmentCount = existing.attachmentCount,
                    bodyRevision = existing.bodyRevision ?: reply.bodyRevision,
                )
            }
        }
    return if (changed) copy(replies = mergedReplies) else this
}

private fun ThreadRepliesReadModel.maxKnownReplySeq(): Long =
    maxOf(snapshotSeq, replies.maxOfOrNull { it.seq } ?: 0L)

private fun selectPreferredReplyCopy(first: ReplyPreview, second: ReplyPreview): ReplyPreview =
    when {
        second.seq != first.seq -> if (second.seq > first.seq) second else first
        replacesReplyPreviewContent(second, first) -> second
        replacesReplyPreviewContent(first, second) -> first
        else -> first
    }

private fun mergeMonotonicWindowReplies(
    held: ThreadRepliesReadModel,
    incoming: ThreadRepliesReadModel,
    targetCount: Int,
    targetSnapshotSeq: Long,
    limit: Int,
): ThreadRepliesReadModel {
    val byId = LinkedHashMap<String, ReplyPreview>(held.replies.size + incoming.replies.size)
    held.replies.forEach { reply ->
        val prior = byId[reply.messageId]
        byId[reply.messageId] = if (prior == null) reply else selectPreferredReplyCopy(prior, reply)
    }
    incoming.replies.forEach { reply ->
        val prior = byId[reply.messageId]
        byId[reply.messageId] = if (prior == null) reply else selectPreferredReplyCopy(prior, reply)
    }
    val sorted =
        byId.values
            .filterNot { it.senderType.equals("system", ignoreCase = true) }
            .sortedBy { it.seq }
            .takeLast(limit)
    if (sorted == held.replies && targetCount == held.replyCount && targetSnapshotSeq == held.snapshotSeq) {
        return held
    }
    return ThreadRepliesReadModel(
        replies = sorted,
        replyCount = targetCount,
        snapshotSeq = targetSnapshotSeq,
    )
}

/**
 * Web `acceptSameWatermarkSnapshot`: at equal watermark and count, adopt [incoming] only when it
 * is strictly richer (more replies, advanced retained seq slot, newer/untruncated content, or a
 * higher snapshot seam with at least as rich a window).
 */
private fun isRicherOrNewerEqualWatermarkWindow(
    held: ThreadRepliesReadModel,
    incoming: ThreadRepliesReadModel,
): Boolean {
    if (incoming.replies.size > held.replies.size) return true
    if (incoming.replies.size < held.replies.size) return false
    for (index in incoming.replies.lastIndex downTo 0) {
        val incomingSeq = incoming.replies[index].seq
        val heldSeq = held.replies[index].seq
        if (incomingSeq != heldSeq) return incomingSeq > heldSeq
    }
    val allSameIdentityAndNoRegression =
        incoming.replies.indices.all { index ->
            val inc = incoming.replies[index]
            val cur = held.replies[index]
            inc.messageId == cur.messageId &&
                inc.seq == cur.seq &&
                !replacesReplyPreviewContent(cur, inc)
        }
    if (allSameIdentityAndNoRegression) {
        val anyContentImproved =
            incoming.replies.indices.any { index ->
                val inc = incoming.replies[index]
                val cur = held.replies[index]
                replacesReplyPreviewContent(inc, cur) ||
                    (inc.attachmentCount != cur.attachmentCount &&
                        replyPreviewContentVersionMillis(inc) >= replyPreviewContentVersionMillis(cur))
            }
        if (anyContentImproved) return true
    }
    return incoming.snapshotSeq > held.snapshotSeq && incoming.replies == held.replies
}

/**
 * Pure authority-aware projection merge for a single parent message scope (`#raft-architecture:#87`).
 *
 * Guarantees:
 * 1. Lower authority NEVER overwrites higher authority (`LocalChildSynthesized < LocalCache < Authoritative`),
 *    returning the exact [held] reference on rejection.
 * 2. Higher authority supersedes lower authority (preserving any newer live content edits on
 *    overlapping `(messageId, seq)` entries via [retainNewerReplyContentFrom]).
 * 3. Within the same authority tier:
 *    - `LocalCache` / `LocalChildSynthesized`: strictly monotonic union.
 *    - `Authoritative` with `rebaseline = true`: generation-fenced authoritative replacement (allows
 *      legitimate deletion-lowered counts and system-only/retracted windows while preserving newer
 *      live reply edits).
 *    - `Authoritative` with `rebaseline = false`: strictly monotonic — stale unordered summaries
 *      never regress confirmed authoritative state; if held is an unconfirmed provisional live frame,
 *      an older summary may backfill older preview slots without lowering `replyCount`.
 * 4. Reference-stable no-op: returns the exact [held] reference whenever nothing semantically changes.
 */
@RaftCoreInternalApi
fun mergeThreadReplyProjection(
    held: ThreadReplyScopeProjection?,
    incoming: ThreadReplyScopeProjection,
    rebaseline: Boolean = false,
    limit: Int = InlineThreadReplyPreviewLimit,
): ThreadReplyScopeProjection {
    if (held == null) return incoming

    // Rule 1: lower authority never overwrites higher authority.
    if (incoming.authority.rank < held.authority.rank) {
        return held
    }

    // Rule 2: higher authority supersedes lower authority.
    if (incoming.authority.rank > held.authority.rank) {
        if (
            incoming.authority == ThreadReplyProjectionAuthority.LocalCache &&
            incoming.model.replies.isEmpty() &&
            held.model.replies.isNotEmpty()
        ) {
            return held
        }
        val retainedModel =
            if (incoming.identity.threadChannelId == held.identity.threadChannelId) {
                incoming.model.retainNewerReplyContentFrom(held.model)
            } else {
                incoming.model
            }
        return incoming.copy(
            model = retainedModel,
            revision = maxOf(held.revision + 1L, incoming.revision),
        )
    }

    // Rule 3: same authority tier.
    if (held.identity.threadChannelId != incoming.identity.threadChannelId) {
        return if (rebaseline && incoming.authority == ThreadReplyProjectionAuthority.Authoritative) {
            incoming.copy(revision = maxOf(held.revision + 1L, incoming.revision))
        } else {
            val heldMaxSeq = held.model.maxKnownReplySeq()
            val incomingMaxSeq = incoming.model.maxKnownReplySeq()
            if (incomingMaxSeq > heldMaxSeq || incoming.model.replyCount > held.model.replyCount) {
                incoming.copy(revision = maxOf(held.revision + 1L, incoming.revision))
            } else {
                held
            }
        }
    }

    if (incoming.authority != ThreadReplyProjectionAuthority.Authoritative) {
        val mergedModel =
            mergeMonotonicWindowReplies(
                held = held.model,
                incoming = incoming.model,
                targetCount = maxOf(held.model.replyCount, incoming.model.replyCount),
                targetSnapshotSeq = maxOf(held.model.snapshotSeq, incoming.model.snapshotSeq),
                limit = limit,
            )
        return if (mergedModel === held.model) {
            held
        } else {
            held.copy(model = mergedModel, revision = held.revision + 1L)
        }
    }

    // Authoritative vs Authoritative.
    if (rebaseline) {
        val retained = incoming.model.retainNewerReplyContentFrom(held.model)
        val nextConfirmed = incoming.authoritativeConfirmedReplyCount ?: retained.replyCount
        return if (
            retained == held.model &&
            nextConfirmed == held.authoritativeConfirmedReplyCount
        ) {
            held
        } else {
            held.copy(
                identity = incoming.identity,
                model = retained,
                authoritativeConfirmedReplyCount = nextConfirmed,
                revision = held.revision + 1L,
            )
        }
    }

    val heldMaxSeq = held.model.maxKnownReplySeq()
    val incomingMaxSeq = incoming.model.maxKnownReplySeq()

    // Stale unordered authoritative summary (lower watermark or lower replyCount).
    if (incomingMaxSeq < heldMaxSeq || incoming.model.replyCount < held.model.replyCount) {
        val heldConfirmed = held.authoritativeConfirmedReplyCount
        if (heldConfirmed != null && heldConfirmed >= held.model.replyCount) {
            return held
        }
        val incomingConfirmed = incoming.authoritativeConfirmedReplyCount
        if (heldConfirmed != null && (incomingConfirmed == null || incomingConfirmed <= heldConfirmed)) {
            return held
        }
        // Held has an unconfirmed live gap at the top of its window (e.g., provisional live frame
        // [r6] count=6, or a live count jump 5 -> 7); allow an intervening authoritative summary
        // ([r3, r4, r5] count=5, or [r4, r5, r6] count=6) to backfill older preview slots
        // monotonically without ever lowering replyCount, inflating snapshotSeq past the snapshot
        // seam, or dropping held's newer replies.
        val mergedCount = maxOf(held.model.replyCount, incoming.model.replyCount)
        val mergedModel =
            mergeMonotonicWindowReplies(
                held = held.model,
                incoming = incoming.model,
                targetCount = mergedCount,
                targetSnapshotSeq = maxOf(held.model.snapshotSeq, incoming.model.snapshotSeq),
                limit = limit,
            )
        val bridgedConfirmed =
            when {
                incomingConfirmed != null &&
                    incomingConfirmed + 1 == mergedCount &&
                    held.model.replies.any { it.seq > incoming.model.snapshotSeq } -> mergedCount
                incomingConfirmed != null -> maxOf(heldConfirmed ?: 0, incomingConfirmed)
                else -> heldConfirmed
            }
        return if (
            mergedModel === held.model &&
            bridgedConfirmed == held.authoritativeConfirmedReplyCount
        ) {
            held
        } else {
            held.copy(
                model = mergedModel,
                authoritativeConfirmedReplyCount = bridgedConfirmed,
                revision = held.revision + 1L,
            )
        }
    }

    // Equal watermark and equal replyCount.
    if (incomingMaxSeq == heldMaxSeq && incoming.model.replyCount == held.model.replyCount) {
        val retained = incoming.model.retainNewerReplyContentFrom(held.model)
        val confirmsWindow =
            held.authoritativeConfirmedReplyCount == null &&
                incoming.authoritativeConfirmedReplyCount != null
        val richer = isRicherOrNewerEqualWatermarkWindow(held.model, retained)
        if (!confirmsWindow && !richer) {
            return held
        }
        val nextConfirmed = incoming.authoritativeConfirmedReplyCount ?: held.authoritativeConfirmedReplyCount
        return if (
            retained == held.model &&
            nextConfirmed == held.authoritativeConfirmedReplyCount
        ) {
            held
        } else {
            held.copy(
                model = retained,
                authoritativeConfirmedReplyCount = nextConfirmed,
                revision = held.revision + 1L,
            )
        }
    }

    // Strictly advancing watermark (or same watermark with higher count, e.g., system-only 1 -> 2).
    val retained = incoming.model.retainNewerReplyContentFrom(held.model)
    val nextConfirmed =
        incoming.authoritativeConfirmedReplyCount
            ?: held.authoritativeConfirmedReplyCount?.takeIf { it >= retained.replyCount }
    return if (
        retained == held.model &&
        nextConfirmed == held.authoritativeConfirmedReplyCount
    ) {
        held
    } else {
        held.copy(
            model = retained,
            authoritativeConfirmedReplyCount = nextConfirmed,
            revision = held.revision + 1L,
        )
    }
}

/**
 * Folds one live `thread:updated` reply frame into [held] using the pinned [applyReplyFrame]
 * reducer while tracking [ThreadReplyScopeProjection.authoritativeConfirmedReplyCount].
 */
@RaftCoreInternalApi
fun applyLiveReplyFrameToProjection(
    held: ThreadReplyScopeProjection?,
    identity: ThreadRepliesScopeIdentity,
    reply: ReplyPreview,
    frameReplyCount: Int,
    limit: Int = InlineThreadReplyPreviewLimit,
): ThreadReplyScopeProjection {
    val cleanCount = frameReplyCount.coerceAtLeast(0)
    if (held == null || held.identity.threadChannelId != identity.threadChannelId) {
        val baseline = initialThreadRepliesReadModel(emptyList(), 0, limit)
        val nextModel = baseline.applyReplyFrame(reply, cleanCount, limit)
        val confirmed = if (cleanCount <= 1) cleanCount else null
        return ThreadReplyScopeProjection(
            identity = identity,
            model = nextModel,
            authority = ThreadReplyProjectionAuthority.Authoritative,
            authoritativeConfirmedReplyCount = confirmed,
            revision = (held?.revision ?: 0L) + 1L,
        )
    }
    if (held.authority != ThreadReplyProjectionAuthority.Authoritative) {
        // Fold onto local cache / child-thread baseline so an active preview window is not shrunk
        // to a single row when the first live reply lands. A replayed frame at or below the cached
        // seam is a reference-stable no-op and must not spuriously promote local cache authority.
        val nextModel = held.model.applyReplyFrame(reply, cleanCount, limit)
        if (nextModel === held.model) return held
        val confirmed = if (cleanCount <= 1) cleanCount else null
        return ThreadReplyScopeProjection(
            identity = identity,
            model = nextModel,
            authority = ThreadReplyProjectionAuthority.Authoritative,
            authoritativeConfirmedReplyCount = confirmed,
            revision = held.revision + 1L,
        )
    }
    val nextModel = held.model.applyReplyFrame(reply, cleanCount, limit)
    val nextConfirmed =
        when {
            held.authoritativeConfirmedReplyCount != null -> {
                when {
                    nextModel.replyCount <= held.authoritativeConfirmedReplyCount ->
                        held.authoritativeConfirmedReplyCount
                    nextModel.replyCount == held.authoritativeConfirmedReplyCount + 1 ->
                        nextModel.replyCount
                    else -> held.authoritativeConfirmedReplyCount
                }
            }
            nextModel.replyCount <= 1 -> nextModel.replyCount
            else -> null
        }
    return if (
        nextModel === held.model &&
        nextConfirmed == held.authoritativeConfirmedReplyCount
    ) {
        held
    } else {
        held.copy(
            model = nextModel,
            authoritativeConfirmedReplyCount = nextConfirmed,
            revision = held.revision + 1L,
        )
    }
}

/**
 * Folds an edited reply (`thread:reply_updated`) into [held] without advancing its seq watermark
 * or changing its authority / confirmed count. Returns `null` when [held] is null and returns the
 * exact [held] reference on no-op.
 */
@RaftCoreInternalApi
fun applyLiveReplyEditToProjection(
    held: ThreadReplyScopeProjection?,
    messageId: String,
    seq: Long,
    content: String,
    updatedAt: String,
    attachmentCount: Int?,
): ThreadReplyScopeProjection? {
    if (held == null) return null
    val updated = held.model.applyReplyUpdate(messageId, seq, content, updatedAt, attachmentCount)
    if (updated === held.model) return held
    return held.copy(
        model = updated,
        revision = held.revision + 1L,
    )
}

/**
 * Folds the viewer's own HTTP-confirmed sent reply onto the parent conversation's projection.
 * Preserves [ThreadReplyProjectionAuthority.Authoritative] when already authoritative; otherwise
 * records as [ThreadReplyProjectionAuthority.LocalCache] so a full server summary can still backfill
 * older slots when needed.
 */
@RaftCoreInternalApi
fun applyConfirmedLocalReplyToProjection(
    held: ThreadReplyScopeProjection?,
    identity: ThreadRepliesScopeIdentity,
    reply: ReplyPreview,
    replyCountAtLeast: Int,
    limit: Int = InlineThreadReplyPreviewLimit,
): ThreadReplyScopeProjection {
    val cleanMinCount = replyCountAtLeast.coerceAtLeast(1)
    if (held == null || held.identity.threadChannelId != identity.threadChannelId) {
        val nextModel =
            initialThreadRepliesReadModel(emptyList(), 0, limit)
                .applyReplyFrame(reply, cleanMinCount, limit)
        return ThreadReplyScopeProjection(
            identity = identity,
            model = nextModel,
            authority = ThreadReplyProjectionAuthority.LocalCache,
            authoritativeConfirmedReplyCount = null,
            revision = (held?.revision ?: 0L) + 1L,
        )
    }
    val isNewer =
        held.model.replies.none { it.messageId == reply.messageId } &&
            reply.seq > held.model.maxKnownReplySeq()
    val targetCount = maxOf(held.model.replyCount + if (isNewer) 1 else 0, cleanMinCount)
    val nextModel = held.model.applyReplyFrame(reply, targetCount, limit)
    val nextConfirmed =
        if (held.authority == ThreadReplyProjectionAuthority.Authoritative && held.authoritativeConfirmedReplyCount != null) {
            when {
                nextModel.replyCount <= held.authoritativeConfirmedReplyCount ->
                    held.authoritativeConfirmedReplyCount
                isNewer && nextModel.replyCount == held.authoritativeConfirmedReplyCount + 1 ->
                    nextModel.replyCount
                else -> held.authoritativeConfirmedReplyCount
            }
        } else {
            held.authoritativeConfirmedReplyCount
        }
    val nextAuthority =
        if (held.authority == ThreadReplyProjectionAuthority.LocalChildSynthesized) {
            ThreadReplyProjectionAuthority.LocalCache
        } else {
            held.authority
        }
    return if (
        nextModel === held.model &&
        nextConfirmed == held.authoritativeConfirmedReplyCount &&
        nextAuthority == held.authority
    ) {
        held
    } else {
        held.copy(
            model = nextModel,
            authority = nextAuthority,
            authoritativeConfirmedReplyCount = nextConfirmed,
            revision = held.revision + 1L,
        )
    }
}

/**
 * Declarative SyncCore demand planner (`#raft-architecture:#87`): computes the bounded batch of
 * `parentMessageId`s that require a targeted `GET /channels/:id/threads?parentMessageIds=...`
 * hydration.
 *
 * Anti-loop guardrails:
 * - An [ThreadReplyProjectionAuthority.Authoritative] projection with
 *   `authoritativeConfirmedReplyCount >= expectedReplyCount` NEVER requests hydration — including
 *   system-only threads (`replies.isEmpty()`) and threads with retracted or `hiddenForMe` replies
 *   (`replies.size < min(expectedReplyCount, limit)`).
 * - Skips local-send rows, already in-flight parent IDs, and parent IDs in failure backoff cooldown.
 * - Preserves input order, deduplicates IDs, and caps the returned batch at [maxBatchSize].
 */
@RaftCoreInternalApi
fun planMissingReplyHydration(
    parents: List<ThreadReplyHydrationExpectation>,
    projections: Map<String, ThreadReplyScopeProjection>,
    inFlightParentIds: Set<String> = emptySet(),
    cooldownParentIds: Set<String> = emptySet(),
    limit: Int = InlineThreadReplyPreviewLimit,
    maxBatchSize: Int = DEFAULT_REPLY_HYDRATION_BATCH_SIZE,
): List<String> {
    if (parents.isEmpty() || maxBatchSize <= 0) return emptyList()
    val planned = ArrayList<String>(minOf(parents.size, maxBatchSize))
    val seen = HashSet<String>(minOf(parents.size, maxBatchSize))
    for (parent in parents) {
        if (planned.size >= maxBatchSize) break
        val parentId = parent.parentMessageId.trim()
        if (parentId.isEmpty() || parent.hasLocalSendState) continue
        if (parentId in inFlightParentIds || parentId in cooldownParentIds) continue
        val expectedCount = parent.expectedReplyCount.coerceAtLeast(0)
        val expectsReplies = expectedCount > 0 || parent.isUnreadJumpTarget
        if (!expectsReplies) continue
        if (parentId in seen) continue
        val projection = projections[parentId]
        val needsHydration =
            when {
                projection == null -> true
                parent.isUnreadJumpTarget -> {
                    val confirmed = projection.authoritativeConfirmedReplyCount
                    projection.authority != ThreadReplyProjectionAuthority.Authoritative ||
                        confirmed == null ||
                        confirmed < maxOf(expectedCount, 1)
                }
                projection.authority == ThreadReplyProjectionAuthority.Authoritative -> {
                    val confirmed = projection.authoritativeConfirmedReplyCount
                    confirmed == null || confirmed < expectedCount
                }
                projection.authority == ThreadReplyProjectionAuthority.LocalCache -> {
                    val expectedPreviewCount = minOf(expectedCount, limit)
                    projection.model.replies.isEmpty() ||
                        projection.model.replyCount < expectedCount ||
                        projection.model.replies.size < expectedPreviewCount
                }
                else -> {
                    // LocalChildSynthesized
                    val expectedPreviewCount = minOf(expectedCount, limit)
                    val newestSeq = projection.model.maxKnownReplySeq()
                    projection.model.replies.isEmpty() ||
                        projection.model.replyCount < expectedCount ||
                        projection.model.replies.size < expectedPreviewCount ||
                        newestSeq < expectedCount.toLong() ||
                        parent.unreadReplyCount > 0
                }
            }
        if (needsHydration) {
            seen += parentId
            planned += parentId
        }
    }
    return planned
}
