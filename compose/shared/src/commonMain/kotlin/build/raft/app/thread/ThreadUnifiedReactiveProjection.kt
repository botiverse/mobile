@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.messageMetadataHasActionCard
import build.raft.app.network.sync.CanonicalActionMetadataV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.toThreadMessageItem
import kotlinx.serialization.json.JsonObject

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

    val hasExistingActionCard = messageMetadataHasActionCard(existing.metadata)
    when (val incomingAction = fact.actionMetadata) {
        is CanonicalActionMetadataV2.ActionCard -> {
            if (!hasExistingActionCard) return false
            if (!canSkipReactiveActionCardProjection(existing, incomingAction)) return false
        }
        is CanonicalActionMetadataV2.ForwardedBundle -> {
            if (existing.forwardBundle == null) return false
        }
        null -> Unit
    }

    val existingRev = existing.bodyRevision
    val incomingRev = fact.bodyRevision?.toLongOrNull()
    val shouldAdoptIncoming =
        shouldAdoptReactiveIncomingBody(
            existingBody = existing.body,
            existingRev = existingRev,
            existingEditedAt = existing.editedAt,
            existingActivityPreviewSeed = existing.activityPreviewSeed,
            incomingIsOlderActionCard = false,
            incomingBody = fact.content,
            incomingRev = incomingRev,
            incomingEditedAt = fact.editedAt,
        )
    if (shouldAdoptIncoming) return false

    val incomingReplyCount = fact.replyCount.coerceAtLeast(0)
    val mergedReplyCount = maxOf(existing.replyCount, incomingReplyCount, existing.inlineReplies?.replyCount ?: 0)
    if (mergedReplyCount != existing.replyCount) return false
    val incomingThreadChannelId = envelope.childReplyScope?.scopeId?.takeIf { it.isNotBlank() }
    val mergedThreadChannelId = existing.threadChannelId?.takeIf { it.isNotBlank() } ?: incomingThreadChannelId
    if (mergedThreadChannelId != existing.threadChannelId) return false
    return true
}

private fun canSkipReactiveActionCardProjection(
    existing: RaftThreadMessageItem,
    incoming: CanonicalActionMetadataV2.ActionCard,
): Boolean {
    val existingMetadata = existing.metadata
    val existingState = existingMetadata["actionCard.state"]?.ifBlank { null } ?: "prepared"
    val incomingState = incoming.state?.trim()?.ifEmpty { null } ?: "prepared"
    if (!existingState.equals(incomingState, ignoreCase = true)) return false
    if (existingMetadata["actionCard.confirmationVersion"] != incoming.confirmationVersion?.toString()) return false
    if (existingMetadata["actionCard.executedAt"] != incoming.executedAt?.takeIf { it.isNotBlank() }) return false
    if (existingMetadata["actionCard.executedByUserId"] != incoming.executedByUserId?.takeIf { it.isNotBlank() }) return false
    if (existingMetadata["actionCard.closedAt"] != incoming.closedAt?.takeIf { it.isNotBlank() }) return false
    if ((existingMetadata["actionCard.handledBy"] != null) != (incoming.handledBy != null)) return false
    if ((existingMetadata["actionCard.seatOutcome"] != null) != (incoming.seatOutcome != null)) return false
    val incomingCardObj = incoming.presentation?.get("card") as? JsonObject
    val incomingHasResult = incomingCardObj?.get("result") != null || incoming.result != null
    val existingHasResult =
        existing.threadActionCard()?.presentationCard?.result != null ||
            existingMetadata["actionCard.resultKind"] != null ||
            existingMetadata["actionCard.resultId"] != null ||
            existingMetadata["actionCard.resultOutcome"] != null
    return incomingHasResult == existingHasResult
}

private fun shouldAdoptReactiveIncomingBody(
    existingBody: String,
    existingRev: Long?,
    existingEditedAt: String?,
    existingActivityPreviewSeed: Boolean,
    incomingIsOlderActionCard: Boolean,
    incomingBody: String,
    incomingRev: Long?,
    incomingEditedAt: String?,
): Boolean {
    if (existingActivityPreviewSeed) return true
    if (incomingIsOlderActionCard) return false
    return when {
        existingRev != null && incomingRev != null ->
            when {
                incomingRev < existingRev -> false
                incomingRev > existingRev -> true
                else ->
                    (
                        incomingBody != existingBody &&
                            !(incomingBody.isBlank() && existingBody.isNotBlank() && incomingEditedAt.isNullOrBlank())
                    ) ||
                        (
                            !incomingEditedAt.isNullOrBlank() &&
                                incomingEditedAt != existingEditedAt &&
                                (existingEditedAt.isNullOrBlank() || incomingEditedAt > existingEditedAt)
                        )
            }
        existingRev != null -> false
        incomingRev != null ->
            !(incomingBody.isBlank() && existingBody.isNotBlank() && incomingEditedAt.isNullOrBlank())
        !incomingEditedAt.isNullOrBlank() && incomingEditedAt != existingEditedAt ->
            existingEditedAt.isNullOrBlank() || incomingEditedAt > existingEditedAt
        !existingEditedAt.isNullOrBlank() && incomingEditedAt.isNullOrBlank() -> false
        incomingBody.isBlank() && existingBody.isNotBlank() -> false
        incomingBody != existingBody -> true
        else -> false
    }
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

    // Priority 2: action-card monotonicity + authoritative bodyRevision comparison.
    val incomingIsOlderActionCard =
        isOlderActionCardCopy(held = existing.metadata, incoming = incoming.metadata)
    val mergedMetadata = mergeReactiveMessageMetadata(existing = existing.metadata, incoming = incoming.metadata)
    val shouldAdoptIncoming =
        shouldAdoptReactiveIncomingBody(
            existingBody = existing.body,
            existingRev = existing.bodyRevision,
            existingEditedAt = existing.editedAt,
            existingActivityPreviewSeed = existing.activityPreviewSeed,
            incomingIsOlderActionCard = incomingIsOlderActionCard,
            incomingBody = incoming.body,
            incomingRev = incoming.bodyRevision,
            incomingEditedAt = incoming.editedAt,
        )

    val mergedInlineReplies = mergeMonotonicInlineReplies(existing.inlineReplies, incoming.inlineReplies)
    val mergedReplyCount = maxOf(existing.replyCount, incoming.replyCount, mergedInlineReplies?.replyCount ?: 0)
    val mergedUnreadReplyCount = maxOf(existing.unreadReplyCount, incoming.unreadReplyCount)
    val mergedThreadChannelId = existing.threadChannelId?.takeIf { it.isNotBlank() } ?: incoming.threadChannelId
    val mergedFirstUnread = incoming.firstUnreadReplyMessageId ?: existing.firstUnreadReplyMessageId

    if (!shouldAdoptIncoming) {
        val replyOrMetadataAdvanced =
            mergedMetadata != existing.metadata ||
                mergedReplyCount != existing.replyCount ||
                mergedUnreadReplyCount != existing.unreadReplyCount ||
                mergedThreadChannelId != existing.threadChannelId ||
                mergedFirstUnread != existing.firstUnreadReplyMessageId ||
                mergedInlineReplies != existing.inlineReplies
        if (!replyOrMetadataAdvanced) return existing
        return existing.copy(
            metadata = mergedMetadata,
            replyCount = mergedReplyCount,
            unreadReplyCount = mergedUnreadReplyCount,
            firstUnreadReplyMessageId = mergedFirstUnread,
            isThreadFollowed = existing.isThreadFollowed || incoming.isThreadFollowed,
            inlineReplies = mergedInlineReplies,
            threadChannelId = mergedThreadChannelId,
        )
    }

    val keepKnownSender =
        incoming.authorName == "Unknown" &&
            existing.authorName.isNotBlank() &&
            existing.authorName != "Unknown"
    val bodyUnchanged = incoming.body == existing.body

    // Preserve monotonic reply counts, action-card definition keys, and viewer-scoped enrichments
    // excluded from V2 shared facts when applying a canonical message update.
    return incoming.copy(
        authorName = if (keepKnownSender) existing.authorName else incoming.authorName,
        authorDescription = incoming.authorDescription ?: existing.authorDescription,
        avatarLabel = if (keepKnownSender && existing.avatarLabel.isNotBlank()) existing.avatarLabel else incoming.avatarLabel,
        avatarWireValue = incoming.avatarWireValue ?: existing.avatarWireValue,
        externalAuthor = existing.externalAuthor ?: incoming.externalAuthor,
        systemEventType = incoming.systemEventType ?: existing.systemEventType,
        metadata = mergedMetadata,
        reactions = mergeReactiveReactions(existing = existing.reactions, incoming = incoming.reactions),
        attachments = mergeReactiveAttachments(existing = existing.attachments, incoming = incoming.attachments),
        commentRef = incoming.commentRef ?: existing.commentRef,
        forwardBundle = incoming.forwardBundle ?: existing.forwardBundle,
        replyCount = mergedReplyCount,
        unreadReplyCount = mergedUnreadReplyCount,
        firstUnreadReplyMessageId = mergedFirstUnread,
        isThreadFollowed = existing.isThreadFollowed || incoming.isThreadFollowed,
        inlineReplies = mergedInlineReplies,
        threadChannelId = mergedThreadChannelId,
        isSaved = existing.isSaved || incoming.isSaved,
        taskId = incoming.taskId ?: existing.taskId,
        taskNumber = incoming.taskNumber ?: existing.taskNumber,
        taskStatus = incoming.taskStatus ?: existing.taskStatus,
        taskAssigneeKind = incoming.taskAssigneeKind ?: existing.taskAssigneeKind,
        taskAssigneeId = incoming.taskAssigneeId ?: existing.taskAssigneeId,
        taskAssigneeName = incoming.taskAssigneeName ?: existing.taskAssigneeName,
        delegatedBy = incoming.delegatedBy ?: existing.delegatedBy,
        externalMentionSpans =
            when {
                incoming.externalMentionSpans.isNotEmpty() -> incoming.externalMentionSpans
                bodyUnchanged -> existing.externalMentionSpans
                else -> emptyList()
            },
        resolvedQuotes =
            when {
                incoming.resolvedQuotes != null -> incoming.resolvedQuotes
                bodyUnchanged -> existing.resolvedQuotes
                else -> null
            },
        quoteStatuses =
            when {
                incoming.quoteStatuses != null -> incoming.quoteStatuses
                bodyUnchanged -> existing.quoteStatuses
                else -> null
            },
        activityPreviewSeed = false,
        activityPreviewTruncated = false,
    )
}

private fun mergeReactiveMessageMetadata(
    existing: Map<String, String>,
    incoming: Map<String, String>,
): Map<String, String> {
    if (existing.isEmpty()) return incoming
    if (incoming.isEmpty()) return existing
    val nonActionBase =
        if (existing.keys.any { !it.startsWith("actionCard.") }) {
            existing.filterKeys { !it.startsWith("actionCard.") } + incoming
        } else {
            incoming
        }
    val merged = nonActionBase.mergedWithHeldActionCardFrom(existing)
    return if (merged == existing) existing else merged
}

private fun mergeReactiveReactions(
    existing: List<RaftThreadReactionItem>,
    incoming: List<RaftThreadReactionItem>,
): List<RaftThreadReactionItem> {
    if (incoming.isEmpty() || existing.isEmpty()) return incoming
    val existingByEmoji = existing.associateBy { it.emoji }
    var changed = false
    val merged =
        incoming.map { reaction ->
            val prior = existingByEmoji[reaction.emoji]
            if (prior != null && (prior.selected || prior.reactorIds.isNotEmpty() || prior.reactorNames.isNotEmpty())) {
                changed = true
                reaction.copy(
                    selected = reaction.selected || prior.selected,
                    reactorIds = reaction.reactorIds.ifEmpty { prior.reactorIds },
                    reactorNames = reaction.reactorNames.ifEmpty { prior.reactorNames },
                )
            } else {
                reaction
            }
        }
    return (if (changed) merged else incoming).orderedLike(existing)
}

private fun mergeReactiveAttachments(
    existing: List<RaftThreadAttachmentItem>,
    incoming: List<RaftThreadAttachmentItem>,
): List<RaftThreadAttachmentItem> {
    if (incoming.isEmpty()) return existing
    if (existing.isEmpty()) return incoming
    val existingById = existing.associateBy { it.id }
    return incoming.map { attachment ->
        val prior = existingById[attachment.id] ?: return@map attachment
        val nextSizeLabel = attachment.sizeLabel.ifBlank { prior.sizeLabel }
        val nextCommentCount = if (attachment.commentCount == 0 && prior.commentCount > 0) prior.commentCount else attachment.commentCount
        if (nextSizeLabel == attachment.sizeLabel && nextCommentCount == attachment.commentCount) {
            attachment
        } else {
            attachment.copy(sizeLabel = nextSizeLabel, commentCount = nextCommentCount)
        }
    }
}
