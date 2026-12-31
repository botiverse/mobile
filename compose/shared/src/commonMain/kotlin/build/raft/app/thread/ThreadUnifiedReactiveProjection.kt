@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.QuestionAskActionCardType
import build.raft.app.data.delegatedReceiptOf
import build.raft.app.data.hasMessageUiMetadata
import build.raft.app.data.isDelegatedReceiptRetractablePending
import build.raft.app.data.isMessageUiSnapshotOmitted
import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.isOlderMessageCardRevision
import build.raft.app.data.isTerminalState
import build.raft.app.data.mergeDelegatedReceiptRetractableFromHeld
import build.raft.app.data.messageMetadataHasActionCard
import build.raft.app.data.messageUiSourceHashOf
import build.raft.app.network.sync.CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.canonicalActionMetadataKindOrNull
import build.raft.app.network.sync.toThreadMessageItem
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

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
            missedAfterSeq = null,
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            backgroundRefreshing = false,
            durableLastKnown = false,
            durableTailGapKnown = false,
            durableStandInSource = ThreadDurableStandInSource.Durable,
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
            val merged = mergeReactiveCanonicalMessage(existing = existing, incoming = incoming, envelope = envelope)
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
                                        envelope = matchingParentEnvelope,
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
    val incomingAction = fact.actionMetadata
    when (incomingAction?.canonicalActionMetadataKindOrNull()) {
        "action-card" -> {
            if (!hasExistingActionCard) return false
            if (!canSkipReactiveActionCardProjection(existing, incomingAction)) return false
        }
        "forwarded-bundle" -> {
            if (existing.forwardBundle == null) return false
        }
        null -> {
            if (existing.metadata.isNotEmpty()) return false
        }
        else -> {
            // Non-action-card schema-v7 kinds (`message-card`, `message-ui`, `delegated-receipt`,
            // system notices, voice call records, etc.) project through the lenient kind reader so
            // updates (card revision bumps, receipt retractions, status changes) never skip.
            return false
        }
    }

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

private fun canSkipReactiveActionCardProjection(
    existing: RaftThreadMessageItem,
    incoming: JsonObject,
): Boolean {
    fun JsonObject.nonBlankString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
    val existingMetadata = existing.metadata
    val existingState = existingMetadata["actionCard.state"]?.ifBlank { null } ?: "prepared"
    val incomingState = incoming.nonBlankString("state")?.trim() ?: "prepared"
    if (!existingState.equals(incomingState, ignoreCase = true)) return false
    val incomingConfirmationVersion = (incoming["confirmationVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.toString()
    if (existingMetadata["actionCard.confirmationVersion"] != incomingConfirmationVersion) return false
    val incomingActionObj = incoming["action"] as? JsonObject
    if (
        actionCardIdentityValueConflicts(existingMetadata["actionCard.sourceServerId"], incoming.nonBlankString("sourceServerId")) ||
        actionCardIdentityValueConflicts(existingMetadata["actionCard.requestId"], incomingActionObj?.nonBlankString("requestId")) ||
        actionCardIdentityValueConflicts(existingMetadata["actionCard.requesterAgentId"], incoming.nonBlankString("requesterAgentId")) ||
        actionCardIdentityValueConflicts(existingMetadata["actionCard.requesterUserId"], incoming.nonBlankString("requesterUserId"))
    ) {
        return false
    }
    if (existingMetadata["actionCard.executedAt"] != incoming.nonBlankString("executedAt")) return false
    if (existingMetadata["actionCard.executedByUserId"] != incoming.nonBlankString("executedByUserId")) return false
    if (existingMetadata["actionCard.closedAt"] != incoming.nonBlankString("closedAt")) return false
    val incomingHandledBy = incoming["handledBy"]?.takeIf { it !is JsonNull }
    val incomingSeatOutcome = incoming["seatOutcome"]?.takeIf { it !is JsonNull }
    if ((existingMetadata["actionCard.handledBy"] != null) != (incomingHandledBy != null)) return false
    if ((existingMetadata["actionCard.seatOutcome"] != null) != (incomingSeatOutcome != null)) return false
    val incomingCardObj = (incoming["presentation"] as? JsonObject)?.get("card") as? JsonObject
    val incomingResult = incoming["result"]?.takeIf { it !is JsonNull }
    val incomingResultObj = incomingResult as? JsonObject
    if (existingMetadata["actionCard.resultKind"] != incomingResultObj?.nonBlankString("kind")) return false
    if (existingMetadata["actionCard.resultOutcome"] != incomingResultObj?.nonBlankString("outcome")) return false
    if (existingMetadata["actionCard.resultNote"] != incomingResultObj?.nonBlankString("note")) return false
    val incomingHasResult = (incomingCardObj?.get("result")?.takeIf { it !is JsonNull } != null) || incomingResult != null
    val existingHasResult =
        existing.threadActionCard()?.presentationCard?.result != null ||
            existingMetadata["actionCard.resultKind"] != null ||
            existingMetadata["actionCard.resultId"] != null ||
            existingMetadata["actionCard.resultOutcome"] != null ||
            existingMetadata["actionCard.resultNote"] != null
    return incomingHasResult == existingHasResult
}

private fun mergeReactiveCanonicalMessage(
    existing: RaftThreadMessageItem,
    incoming: RaftThreadMessageItem,
    envelope: CanonicalMessageEnvelopeV2,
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
            metadata = emptyMap(),
            activityPreviewSeed = false,
            activityPreviewTruncated = false,
        ).withoutRetractedContent()
    }
    if (existing.isRetracted) return existing

    // Action-card monotonicity + backfilling ONLY keys proven unprojected by V2's schema, plus
    // message-card revision monotonicity and live snapshot/retractable preservation for schema v7.
    val incomingV2ActionCard =
        envelope.fact.actionMetadata?.takeIf { it.canonicalActionMetadataKindOrNull() == "action-card" }
    val incomingIsOlderActionCard =
        incomingV2ActionCard != null &&
            isOlderActionCardCopy(held = existing.metadata, incoming = incoming.metadata)
    val incomingIsOlderMessageCard =
        incomingV2ActionCard == null &&
            isOlderMessageCardRevision(held = existing.metadata, incoming = incoming.metadata)
    val mergedMetadata =
        mergeReactiveV2ActionCardMetadata(
            existing = existing,
            incoming = incoming,
            v2Card = incomingV2ActionCard,
            incomingIsOlderActionCard = incomingIsOlderActionCard,
        )
    // When `applyActionCardUpdated` updates V2's card to terminal before V2's `fact.content` receives
    // the server's answered summary line, or when V2 emits an older pre-answer card snapshot or older
    // `message-card` revision, keep the body already rendered on screen.
    val preserveAnsweredCardBody =
        incomingIsOlderActionCard ||
            incomingIsOlderMessageCard ||
            (
                incomingV2ActionCard != null &&
                    incoming.body.isBlank() &&
                    existing.body.isNotBlank() &&
                    incoming.editedAt.isNullOrBlank() &&
                    existing.threadActionCard()?.isTerminalState == true
            )

    // Priority 2: authoritative bodyRevision comparison.
    val existingRev = existing.bodyRevision
    val incomingRev = incoming.bodyRevision
    val shouldAdoptIncoming =
        if (preserveAnsweredCardBody && !existing.activityPreviewSeed) {
            false
        } else {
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
        }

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

    // Preserve monotonic reply counts, inline reply chips, and V2-unprojected question-card keys.
    return incoming.copy(
        metadata = mergedMetadata,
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

private fun mergeReactiveV2ActionCardMetadata(
    existing: RaftThreadMessageItem,
    incoming: RaftThreadMessageItem,
    v2Card: JsonObject?,
    incomingIsOlderActionCard: Boolean,
): Map<String, String> {
    if (v2Card == null) {
        if (isOlderMessageCardRevision(held = existing.metadata, incoming = incoming.metadata)) {
            return existing.metadata
        }
        // Durable v7 omits >64 KiB `message-ui.snapshot` on disk; never overwrite a live full
        // snapshot for the same `sourceHash` when a reactive V2 update arrives.
        val incomingUiHash = if (isMessageUiSnapshotOmitted(incoming.metadata)) messageUiSourceHashOf(incoming.metadata) else null
        if (
            incomingUiHash != null &&
            hasMessageUiMetadata(existing.metadata) &&
            !isMessageUiSnapshotOmitted(existing.metadata) &&
            messageUiSourceHashOf(existing.metadata) == incomingUiHash
        ) {
            return existing.metadata
        }
        // Durable v7 strips viewer-scoped `delegated-receipt.retractable` on disk; preserve the
        // live viewer-scoped `retractable` flags for non-retracted lines while adopting any new
        // `deletedAt` from V2.
        if (
            isDelegatedReceiptRetractablePending(incoming.metadata) &&
            !isDelegatedReceiptRetractablePending(existing.metadata) &&
            delegatedReceiptOf(existing.metadata) != null
        ) {
            val mergedReceipt = mergeDelegatedReceiptRetractableFromHeld(existing.metadata, incoming.metadata)
            return if (mergedReceipt == existing.metadata) existing.metadata else mergedReceipt
        }
        return incoming.metadata
    }
    if (!messageMetadataHasActionCard(incoming.metadata) || !messageMetadataHasActionCard(existing.metadata)) {
        return incoming.metadata
    }
    if (incomingIsOlderActionCard) {
        return incoming.metadata.withHeldActionCardKeys(existing.metadata)
    }
    val incomingActionType =
        ((v2Card["action"] as? JsonObject)?.get("type") as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
    if (
        !incomingActionType.equals(QuestionAskActionCardType, ignoreCase = true) ||
        !existing.metadata["actionCard.type"].equals(QuestionAskActionCardType, ignoreCase = true)
    ) {
        return incoming.metadata
    }
    // Same card identity guard: `message.id` is the primary key of `action_cards` on the server,
    // and fixed identity metadata keys must not conflict when both sides carry them.
    val sameCardIdentity =
        existing.id.isNotBlank() &&
            existing.id == incoming.id &&
            !actionCardIdentityKeyConflicts(existing.metadata, incoming.metadata, "actionCard.sourceServerId") &&
            !actionCardIdentityKeyConflicts(existing.metadata, incoming.metadata, "actionCard.requestId") &&
            !actionCardIdentityKeyConflicts(existing.metadata, incoming.metadata, "actionCard.requesterAgentId") &&
            !actionCardIdentityKeyConflicts(existing.metadata, incoming.metadata, "actionCard.requesterUserId")
    // Served `question:ask` cards omit `confirmationVersion` (`null`) until re-confirmation /
    // channel conversion bumps it (slock #18809; Hands 4c92a239). Matching `confirmationVersion`
    // (both `null` or both the same non-null version) keeps V2-unprojected question keys intact,
    // while any version change (`null -> 2`, `1 -> 2`, `1 -> null`), identity conflict, or
    // terminal -> non-terminal reopen still refuses backfilling.
    val heldConfirmationVersion = existing.metadata["actionCard.confirmationVersion"]?.takeIf { it.isNotBlank() }
    val incomingConfirmationVersion = incoming.metadata["actionCard.confirmationVersion"]?.takeIf { it.isNotBlank() }
    val sameConfirmationVersion = heldConfirmationVersion == incomingConfirmationVersion
    val reopened =
        existing.threadActionCard()?.isTerminalState == true &&
            incoming.threadActionCard()?.isTerminalState != true
    if (!sameCardIdentity || !sameConfirmationVersion || reopened) {
        return incoming.metadata
    }
    var backfilled: LinkedHashMap<String, String>? = null
    for (key in CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS) {
        // Every key in CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS is absent from
        // CanonicalActionCardActionV2 by schema; if a future V2 schema projects any of them
        // (including `questionAsksAnyone`), never overwrite or mix addressee variants.
        if (key in incoming.metadata) continue
        if (
            (key == "actionCard.questionAddresseeUserId" || key == "actionCard.questionAddresseeHandle") &&
            incoming.metadata["actionCard.questionAsksAnyone"] == "true"
        ) {
            continue
        }
        val heldValue = existing.metadata[key]
        if (!heldValue.isNullOrBlank()) {
            val map = backfilled ?: LinkedHashMap<String, String>(4).also { backfilled = it }
            map[key] = heldValue
        }
    }
    val additions = backfilled ?: return incoming.metadata
    val merged = incoming.metadata + additions
    return if (merged == existing.metadata) existing.metadata else merged
}

private fun actionCardIdentityKeyConflicts(
    held: Map<String, String>,
    incoming: Map<String, String>,
    key: String,
): Boolean = actionCardIdentityValueConflicts(held[key], incoming[key])

private fun actionCardIdentityValueConflicts(
    held: String?,
    incoming: String?,
): Boolean {
    val heldValue = held?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val incomingValue = incoming?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return heldValue != incomingValue
}
