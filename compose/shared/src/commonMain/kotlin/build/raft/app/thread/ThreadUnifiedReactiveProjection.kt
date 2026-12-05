@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.toThreadMessageItem

/**
 * Unified Message Sync Engine Phase 2a (RFC v9): projects reactive [UnifiedScopeProjection]
 * snapshots from the SQLite invalidation bus into [RaftThreadScreenPayload] through the single
 * reducer (`reducePayloadPatch`), strictly preserving tombstones, `bodyRevision` monotonicity,
 * `hiddenForMe` overlays, local pending sends, and inline reply chips.
 *
 * Returns the exact [currentPayload] reference when nothing changed so callers emit zero redundant
 * state updates.
 */
internal fun applyUnifiedScopeProjectionToPayload(
    currentPayload: RaftThreadScreenPayload,
    projection: UnifiedScopeProjection,
    currentUserId: String,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
    diagnostics: (String) -> Unit = {},
): RaftThreadScreenPayload {
    if (projection.evicted) {
        val isReplyThread = currentPayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread
        return currentPayload.copy(
            messages = emptyList(),
            originMessage = null,
            originStatus = if (isReplyThread) "missing" else currentPayload.originStatus,
            originNeedsSilentHydration = false,
            canLoadMoreBefore = false,
            canLoadMoreAfter = false,
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            backgroundRefreshing = false,
            durableLastKnown = false,
            durableHasOlderStored = false,
            durableHasNewerStored = false,
        )
    }

    val canonicalById = LinkedHashMap<String, RaftThreadMessageItem>(projection.canonicalEnvelopes.size)
    projection.canonicalEnvelopes.forEach { envelope ->
        val projected =
            envelope.toThreadMessageItem(
                currentUserId = currentUserId,
                diagnostics = diagnostics,
            )?.withUnifiedLocalMemberFallback(
                sourceSenderNameBlank = envelope.fact.senderName.isBlank(),
                memberResolver = memberResolver,
            ) ?: return@forEach
        canonicalById[projected.id] = projected
    }

    var messagesChanged = false
    val nextMessages =
        buildList(currentPayload.messages.size) {
            currentPayload.messages.forEach { existing ->
                if (existing.hasLocalSendState()) {
                    add(existing)
                    return@forEach
                }
                if (existing.id in projection.hiddenForMeMessageIds) {
                    if (existing.keepsHiddenForMePlaceholder()) {
                        val placeholder = existing.asHiddenForMePlaceholder()
                        if (placeholder != existing) messagesChanged = true
                        add(placeholder)
                    } else {
                        messagesChanged = true
                    }
                    return@forEach
                }
                val incoming = canonicalById[existing.id]
                if (incoming == null) {
                    add(existing)
                    return@forEach
                }
                val merged = mergeReactiveCanonicalMessage(existing = existing, incoming = incoming)
                if (merged !== existing && merged != existing) {
                    messagesChanged = true
                }
                add(merged)
            }
        }

    var nextOrigin = currentPayload.originMessage
    var nextOriginStatus = currentPayload.originStatus
    var nextOriginErrorCode = currentPayload.originErrorCode
    var nextOriginNeedsHydration = currentPayload.originNeedsSilentHydration

    if (currentPayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
        val targetParentId =
            currentPayload.originMessage?.id?.trim()?.takeIf { it.isNotEmpty() }
                ?: currentPayload.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: currentPayload.originParentMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (targetParentId != null) {
            val projectedCanonicalParent =
                projection.parentCanonicalFact
                    ?.takeIf { it.envelope.fact.id == targetParentId }
                    ?.envelope
                    ?.let { envelope ->
                        envelope.toThreadMessageItem(
                            currentUserId = currentUserId,
                            diagnostics = diagnostics,
                        )?.withUnifiedLocalMemberFallback(
                            sourceSenderNameBlank = envelope.fact.senderName.isBlank(),
                            memberResolver = memberResolver,
                        )
                    }
            val matchingParentPreview =
                projection.parentPreview?.takeIf { it.preview.id == targetParentId }
            when {
                projection.parentHiddenForMe -> {
                    val base = currentPayload.originMessage ?: projectedCanonicalParent
                    if (base != null) {
                        val placeholder = base.asHiddenForMePlaceholder()
                        if (placeholder != currentPayload.originMessage) {
                            nextOrigin = placeholder
                        }
                        nextOriginStatus = "loaded"
                        nextOriginErrorCode = null
                        nextOriginNeedsHydration = false
                    }
                }

                projectedCanonicalParent != null -> {
                    val currentOrigin = currentPayload.originMessage
                    if (currentOrigin == null) {
                        nextOrigin = projectedCanonicalParent
                        nextOriginStatus = "loaded"
                        nextOriginErrorCode = null
                        nextOriginNeedsHydration = false
                    } else {
                        val mergedOrigin =
                            mergeReactiveCanonicalMessage(
                                existing = currentOrigin,
                                incoming = projectedCanonicalParent,
                            )
                        if (mergedOrigin !== currentOrigin && mergedOrigin != currentOrigin) {
                            nextOrigin = mergedOrigin
                        }
                        if (nextOriginNeedsHydration) {
                            nextOriginNeedsHydration = false
                        }
                    }
                }

                currentPayload.originMessage == null && matchingParentPreview != null -> {
                    val stub =
                        matchingParentPreview.preview.toUnifiedPreviewThreadMessageItem(
                            currentUserId = currentUserId,
                            memberResolver = memberResolver,
                        )
                    if (stub != null) {
                        nextOrigin = stub
                        nextOriginStatus = "loaded"
                        nextOriginErrorCode = null
                        nextOriginNeedsHydration = true
                    }
                }
            }
        }
    }

    val originChanged =
        nextOrigin != currentPayload.originMessage ||
            nextOriginStatus != currentPayload.originStatus ||
            nextOriginErrorCode != currentPayload.originErrorCode ||
            nextOriginNeedsHydration != currentPayload.originNeedsSilentHydration

    if (!messagesChanged && !originChanged) {
        return currentPayload
    }
    return currentPayload.copy(
        messages = if (messagesChanged) nextMessages else currentPayload.messages,
        originMessage = nextOrigin,
        originStatus = nextOriginStatus,
        originErrorCode = nextOriginErrorCode,
        originNeedsSilentHydration = nextOriginNeedsHydration,
    )
}

private fun mergeReactiveCanonicalMessage(
    existing: RaftThreadMessageItem,
    incoming: RaftThreadMessageItem,
): RaftThreadMessageItem {
    // One-way viewer-private hiddenForMe never reverts.
    if (existing.hiddenForMe) return existing
    if (incoming.hiddenForMe) return existing.asHiddenForMePlaceholder()

    // Priority 1: one-way retraction tombstone wins forever.
    if (incoming.isRetracted) {
        val mergedRev =
            when {
                existing.bodyRevision != null && incoming.bodyRevision != null ->
                    maxOf(existing.bodyRevision, incoming.bodyRevision)
                else -> incoming.bodyRevision ?: existing.bodyRevision
            }
        return existing.copy(
            deletedAt = incoming.deletedAt,
            deletedBy = incoming.deletedBy ?: existing.deletedBy,
            body = incoming.body,
            bodyRevision = mergedRev,
            activityPreviewSeed = false,
            activityPreviewTruncated = false,
        ).withoutRetractedContent()
    }
    if (existing.isRetracted) return existing

    // Priority 2: authoritative bodyRevision comparison.
    val existingRev = existing.bodyRevision
    val incomingRev = incoming.bodyRevision
    val shouldAdoptIncoming =
        when {
            existingRev != null && incomingRev != null ->
                when {
                    incomingRev < existingRev -> false
                    incomingRev > existingRev -> true
                    else ->
                        existing.activityPreviewSeed ||
                            incoming.body != existing.body ||
                            incoming.editedAt != existing.editedAt
                }
            incomingRev != null -> true
            existing.activityPreviewSeed -> true
            !incoming.editedAt.isNullOrBlank() && incoming.editedAt != existing.editedAt ->
                existing.editedAt.isNullOrBlank() || incoming.editedAt > existing.editedAt
            incoming.body != existing.body -> true
            else -> false
        }

    val mergedInlineReplies = mergeMonotonicInlineReplies(existing.inlineReplies, incoming.inlineReplies)
    val mergedReplyCount = maxOf(existing.replyCount, incoming.replyCount, mergedInlineReplies?.replyCount ?: 0)
    val mergedUnreadReplyCount = maxOf(existing.unreadReplyCount, incoming.unreadReplyCount)
    val mergedThreadChannelId = existing.threadChannelId?.takeIf { it.isNotBlank() } ?: incoming.threadChannelId
    val mergedFirstUnread = incoming.firstUnreadReplyMessageId ?: existing.firstUnreadReplyMessageId

    if (!shouldAdoptIncoming) {
        val replyMetadataAdvanced =
            mergedReplyCount != existing.replyCount ||
                mergedUnreadReplyCount != existing.unreadReplyCount ||
                mergedThreadChannelId != existing.threadChannelId ||
                mergedFirstUnread != existing.firstUnreadReplyMessageId ||
                mergedInlineReplies != existing.inlineReplies
        if (!replyMetadataAdvanced) return existing
        return existing.copy(
            replyCount = mergedReplyCount,
            unreadReplyCount = mergedUnreadReplyCount,
            firstUnreadReplyMessageId = mergedFirstUnread,
            isThreadFollowed = existing.isThreadFollowed || incoming.isThreadFollowed,
            inlineReplies = mergedInlineReplies,
            threadChannelId = mergedThreadChannelId,
        )
    }

    // Preserve monotonic reply counts and inline reply chips when applying a canonical message update.
    return incoming.copy(
        replyCount = mergedReplyCount,
        unreadReplyCount = mergedUnreadReplyCount,
        firstUnreadReplyMessageId = mergedFirstUnread,
        isThreadFollowed = existing.isThreadFollowed || incoming.isThreadFollowed,
        inlineReplies = mergedInlineReplies,
        threadChannelId = mergedThreadChannelId,
        isSaved = existing.isSaved || incoming.isSaved,
        activityPreviewSeed = false,
        activityPreviewTruncated = false,
    )
}
