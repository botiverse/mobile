@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.MessageSyncScopeChangeReason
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
        if (projection.lastChangeReason != MessageSyncScopeChangeReason.ScopeEvicted) {
            return currentPayload
        }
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

    val currentMessages = currentPayload.messages
    val hasEnvelopeUpdates = projection.canonicalEnvelopes.isNotEmpty()
    val hasHiddenUpdates = projection.hiddenForMeMessageIds.isNotEmpty()
    val envelopesById =
        if (!hasEnvelopeUpdates || currentMessages.isEmpty()) {
            emptyMap()
        } else {
            LinkedHashMap<String, CanonicalMessageEnvelopeV2>(projection.canonicalEnvelopes.size).also { map ->
                projection.canonicalEnvelopes.forEach { envelope ->
                    map[envelope.fact.id] = envelope
                }
            }
        }

    var mutableMessages: ArrayList<RaftThreadMessageItem>? = null
    if (currentMessages.isNotEmpty() && (hasEnvelopeUpdates || hasHiddenUpdates)) {
        fun ensureMutableCopy(prefixCount: Int): ArrayList<RaftThreadMessageItem> =
            mutableMessages ?: ArrayList<RaftThreadMessageItem>(currentMessages.size).also { copy ->
                for (i in 0 until prefixCount) {
                    copy.add(currentMessages[i])
                }
                mutableMessages = copy
            }

        for (index in currentMessages.indices) {
            val existing = currentMessages[index]
            if (existing.hasLocalSendState()) {
                mutableMessages?.add(existing)
                continue
            }
            if (hasHiddenUpdates && existing.id in projection.hiddenForMeMessageIds) {
                if (existing.keepsHiddenForMePlaceholder()) {
                    val placeholder = existing.asHiddenForMePlaceholder()
                    if (placeholder != existing) {
                        ensureMutableCopy(index).add(placeholder)
                    } else {
                        mutableMessages?.add(existing)
                    }
                } else {
                    ensureMutableCopy(index)
                }
                continue
            }
            val envelope = if (hasEnvelopeUpdates) envelopesById[existing.id] else null
            if (envelope == null || canSkipReactiveEnvelopeProjection(existing = existing, envelope = envelope)) {
                mutableMessages?.add(existing)
                continue
            }
            val incoming =
                envelope.toThreadMessageItem(
                    currentUserId = currentUserId,
                    diagnostics = diagnostics,
                )?.withUnifiedLocalMemberFallback(
                    sourceSenderNameBlank = envelope.fact.senderName.isBlank(),
                    memberResolver = memberResolver,
                )
            if (incoming == null) {
                mutableMessages?.add(existing)
                continue
            }
            val merged = mergeReactiveCanonicalMessage(existing = existing, incoming = incoming)
            if (merged !== existing && merged != existing) {
                ensureMutableCopy(index).add(merged)
            } else {
                mutableMessages?.add(existing)
            }
        }
    }
    val messagesChanged = mutableMessages != null
    val nextMessages = mutableMessages ?: currentMessages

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
            val matchingParentEnvelope =
                projection.parentCanonicalFact
                    ?.takeIf { it.envelope.fact.id == targetParentId }
                    ?.envelope
            val matchingParentPreview =
                projection.parentPreview?.takeIf { it.preview.id == targetParentId }
            when {
                projection.parentHiddenForMe -> {
                    val base =
                        currentPayload.originMessage ?: matchingParentEnvelope?.let { envelope ->
                            envelope.toThreadMessageItem(
                                currentUserId = currentUserId,
                                diagnostics = diagnostics,
                            )?.withUnifiedLocalMemberFallback(
                                sourceSenderNameBlank = envelope.fact.senderName.isBlank(),
                                memberResolver = memberResolver,
                            )
                        }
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

                matchingParentEnvelope != null -> {
                    val currentOrigin = currentPayload.originMessage
                    if (currentOrigin != null &&
                        !nextOriginNeedsHydration &&
                        canSkipReactiveEnvelopeProjection(existing = currentOrigin, envelope = matchingParentEnvelope)
                    ) {
                        // Exact match with the rendered origin row; skip full V2 item projection.
                    } else {
                        val projectedCanonicalParent =
                            matchingParentEnvelope.toThreadMessageItem(
                                currentUserId = currentUserId,
                                diagnostics = diagnostics,
                            )?.withUnifiedLocalMemberFallback(
                                sourceSenderNameBlank = matchingParentEnvelope.fact.senderName.isBlank(),
                                memberResolver = memberResolver,
                            )
                        if (projectedCanonicalParent != null) {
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
                        } else if (currentOrigin == null && matchingParentPreview != null) {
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

/**
 * Fast-path equivalence check against [mergeReactiveCanonicalMessage] for a
 * [CanonicalMessageEnvelopeV2] before allocating a full [RaftThreadMessageItem] (timestamp parsing,
 * action-card metadata shaping, reaction/attachment mapping, and local member lookups).
 *
 * Returns `true` only when [mergeReactiveCanonicalMessage] is guaranteed to return [existing]
 * unchanged. `CanonicalMessageEnvelopeV2.toThreadMessageItem` never populates `hiddenForMe`,
 * `unreadReplyCount`, `firstUnreadReplyMessageId`, `inlineReplies`, or `isThreadFollowed`.
 */
private fun canSkipReactiveEnvelopeProjection(
    existing: RaftThreadMessageItem,
    envelope: CanonicalMessageEnvelopeV2,
): Boolean {
    if (existing.hiddenForMe) return true
    val fact = envelope.fact
    if (!fact.deletedAt.isNullOrBlank()) return false
    if (existing.isRetracted) return true

    val existingRev = existing.bodyRevision
    val incomingRev = fact.bodyRevision?.toLongOrNull()
    val existingEditedAt = existing.editedAt
    val incomingEditedAt = fact.editedAt
    val shouldAdoptIncoming =
        when {
            existingRev != null && incomingRev != null ->
                when {
                    incomingRev < existingRev -> false
                    incomingRev > existingRev -> true
                    else ->
                        existing.activityPreviewSeed ||
                            fact.content != existing.body ||
                            incomingEditedAt != existingEditedAt
                }
            incomingRev != null -> true
            existing.activityPreviewSeed -> true
            !incomingEditedAt.isNullOrBlank() && incomingEditedAt != existingEditedAt ->
                existingEditedAt.isNullOrBlank() || incomingEditedAt > existingEditedAt
            fact.content != existing.body -> true
            else -> false
        }
    if (shouldAdoptIncoming) return false

    val incomingReplyCount = fact.replyCount.coerceAtLeast(0)
    val mergedReplyCount = maxOf(existing.replyCount, incomingReplyCount, existing.inlineReplies?.replyCount ?: 0)
    if (mergedReplyCount != existing.replyCount) return false
    val incomingThreadChannelId = envelope.childReplyScope?.scopeId?.takeIf { it.isNotBlank() }
    val mergedThreadChannelId = existing.threadChannelId?.takeIf { it.isNotBlank() } ?: incomingThreadChannelId
    if (mergedThreadChannelId != existing.threadChannelId) return false
    return true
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
