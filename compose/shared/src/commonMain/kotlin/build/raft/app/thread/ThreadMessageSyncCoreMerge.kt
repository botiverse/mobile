package build.raft.app.thread

import build.raft.app.data.ThreadActionCard
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.raftLogWarn
import build.raft.messagesync.core.ActionCardFacts
import build.raft.messagesync.core.ActionCardMergeOutcome
import build.raft.messagesync.core.MentionSpanFact
import build.raft.messagesync.core.MessageFactCompleteness
import build.raft.messagesync.core.MessageLatticeMergeResult
import build.raft.messagesync.core.MessageLatticeSnapshot
import build.raft.messagesync.core.MessageSeqConflict
import build.raft.messagesync.core.MessageVersionMergeDecision
import build.raft.messagesync.core.mergeActionCardFacts
import build.raft.messagesync.core.mergeMessageLattice

// #378 step 0: the thread screen's adapter to message-sync-core's per-message rule
// (`mergeMessageLattice`). Nothing calls it yet: steps 1-5 move the merge paths onto it one by one,
// behind the `Legacy | SyncCore` choice. Core decides the facts of one server message from the held
// and the incoming copy; the list (membership, order, local sends, keys, viewer overlays) stays here.

/**
 * Which rule set merges held message facts onto an incoming thread timeline copy (#378):
 * - [Legacy]: the screen's original `withKnown*From` / `withNewerServerCopiesFrom` helpers
 *   (default until Step 6 removes them, and active whenever `mobile_thread_merge_sync_core_v0` is OFF).
 * - [SyncCore]: `:message-sync-core`'s [mergeMessageLattice] via [withHeldFactsThroughSyncCore]
 *   and [withIncomingCopiesThroughSyncCore].
 */
internal enum class ThreadHeldFactsMerge {
    Legacy,
    SyncCore,
}

/**
 * What an incoming copy of a message is, which tells core "omitted" from "empty" (the screen item has
 * no unknown-field set):
 * - [FullRead]: a refresh, catch-up or hydration row. Every aggregate is present and empty means none;
 *   the copy's sticky facts (delegated label, mention spans, an older action card) are still kept.
 * - [SparsePatch]: a realtime update, a sync-resume row, a page row (D5). Empty or blank means omitted.
 */
internal enum class ThreadIncomingCopy {
    FullRead,
    SparsePatch,
}

/**
 * [this] held copy merged with [incoming] (the same message) through message-sync-core. Returns this
 * held instance when core changes nothing, the [incoming] instance when core takes it whole, and a
 * new item only when the facts really mix. Rows with local send state never go through core: they
 * belong to the pending-send journal (the incoming row on a [ThreadIncomingCopy.FullRead], the held
 * row on a [ThreadIncomingCopy.SparsePatch]).
 */
internal fun RaftThreadMessageItem.mergedThroughSyncCore(
    incoming: RaftThreadMessageItem,
    kind: ThreadIncomingCopy,
    onSeqConflict: ((messageId: String, conflict: MessageSeqConflict) -> Unit)? = null,
    onCoreMergeCall: ((messageId: String) -> Unit)? = null,
): RaftThreadMessageItem {
    val held = this
    if (incoming === held) return held
    if (incoming.id != held.id || held.id.isBlank()) return incoming
    if (held.isOutsideSyncCore() || incoming.isOutsideSyncCore()) {
        return if (kind == ThreadIncomingCopy.FullRead) incoming else held
    }
    if (incoming == held) return held
    onCoreMergeCall?.invoke(held.id)
    val result = mergeMessageLattice(stored = held.toHeldLatticeSnapshot(), incoming = incoming.toIncomingLatticeSnapshot(kind))
    result.seqConflict?.let { reportThreadMergeSeqConflict(held.id, it, onSeqConflict) }
    val merged = held.withFactsFrom(incoming, kind, result)
    return when (merged) {
        held -> held
        incoming -> incoming
        else -> merged
    }
}

/**
 * #378 step 5: [mergeRealtimeUpdate] through `:message-sync-core` in [ThreadIncomingCopy.SparsePatch]
 * mode. Core resolves rows 1-10 (including D1-D4); the viewer's realtime reaction overlay
 * ([reactionUpdate], [preserveExistingReactions]) stays local unless the incoming copy was refused
 * whole or the merged row is retracted / hidden for me.
 */
internal fun RaftThreadMessageItem.mergedRealtimeUpdateThroughSyncCore(
    update: RaftThreadMessageItem,
    reactionUpdate: List<RaftThreadReactionItem>? = null,
    preserveExistingReactions: Boolean = false,
    onSeqConflict: ((messageId: String, conflict: MessageSeqConflict) -> Unit)? = null,
): RaftThreadMessageItem {
    val held = this
    if (held.isOutsideSyncCore() || update.isOutsideSyncCore()) return held
    if (update.id != held.id || held.id.isBlank()) return update
    if (update === held || update == held) {
        return held.withRealtimeReactionOverlay(
            held = held,
            reactionUpdate = reactionUpdate,
            preserveExistingReactions = preserveExistingReactions,
        )
    }
    val result =
        mergeMessageLattice(
            stored = held.toHeldLatticeSnapshot(),
            incoming = update.toIncomingLatticeSnapshot(ThreadIncomingCopy.SparsePatch),
        )
    result.seqConflict?.let { reportThreadMergeSeqConflict(held.id, it, onSeqConflict) }
    val merged = held.withFactsFrom(update, ThreadIncomingCopy.SparsePatch, result)
    val withReactions =
        if (result.rejectedWholeCopy) {
            merged
        } else {
            merged.withRealtimeReactionOverlay(
                held = held,
                reactionUpdate = reactionUpdate,
                preserveExistingReactions = preserveExistingReactions,
            )
        }
    return when (withReactions) {
        held -> held
        update -> update
        else -> withReactions
    }
}

private fun RaftThreadMessageItem.withRealtimeReactionOverlay(
    held: RaftThreadMessageItem,
    reactionUpdate: List<RaftThreadReactionItem>?,
    preserveExistingReactions: Boolean,
): RaftThreadMessageItem {
    if (isRetracted || hiddenForMe) return this
    val nextReactions =
        when {
            preserveExistingReactions -> held.reactions
            reactionUpdate != null -> reactionUpdate.orderedLike(held.reactions)
            else -> reactions
        }
    return if (nextReactions == reactions) this else copy(reactions = nextReactions)
}

/**
 * #378 step 5: [withActionCard] through `:message-sync-core`'s [mergeActionCardFacts], applying
 * `KeepHeld`, `TakeIncoming`, and `TakeIncomingWithHeldOptionalKeys`.
 */
internal fun RaftThreadMessageItem.withActionCardThroughSyncCore(card: ThreadActionCard): RaftThreadMessageItem {
    val incomingMetadata = card.toMessageMetadata()
    val heldFacts = metadata.actionCardFactsOrNull()
    val incomingFacts =
        ActionCardFacts(
            state = card.state,
            confirmationVersion = card.confirmationVersion,
            executedAt = card.executedAt,
            hasResult = card.presentationCard?.result != null,
            optionalKeys =
                ThreadMergeOneWayActionCardKeys.filterTo(HashSet()) {
                    !incomingMetadata["$ActionCardKeyPrefix$it"].isNullOrBlank()
                },
        )
    val merge = mergeActionCardFacts(held = heldFacts, incoming = incomingFacts)
    val nextMetadata =
        when (merge.outcome) {
            ActionCardMergeOutcome.NoCard,
            ActionCardMergeOutcome.KeepHeld -> return this
            ActionCardMergeOutcome.TakeIncoming ->
                metadata.filterKeys { !it.startsWith(ActionCardKeyPrefix) } + incomingMetadata
            ActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys -> {
                val kept =
                    merge.heldOptionalKeys
                        .mapNotNull { name ->
                            metadata["$ActionCardKeyPrefix$name"]?.let { "$ActionCardKeyPrefix$name" to it }
                        }
                        .toMap()
                metadata.filterKeys { !it.startsWith(ActionCardKeyPrefix) } + incomingMetadata + kept
            }
        }
    return if (nextMetadata == metadata) this else copy(metadata = nextMetadata)
}

/**
 * [mergedThroughSyncCore] over a list of incoming copies (this list) against the [held] copies (and
 * optional [heldOrigin]), by id: only ids present in both go through core, and local-send rows are
 * skipped. Returns [held] when every merged row resolves to the exact held instance in order, or
 * returns this list itself when no row changes.
 */
internal fun List<RaftThreadMessageItem>.withHeldFactsThroughSyncCore(
    held: List<RaftThreadMessageItem>,
    kind: ThreadIncomingCopy,
    heldOrigin: RaftThreadMessageItem? = null,
    onCoreMergeCall: ((messageId: String) -> Unit)? = null,
): List<RaftThreadMessageItem> {
    if (isEmpty() || (held.isEmpty() && heldOrigin == null)) return this
    val expectedEntries = held.size + if (heldOrigin != null) 1 else 0
    val heldById = HashMap<String, RaftThreadMessageItem>(expectedEntries * 4 / 3 + 1)
    for (message in held) {
        if (message.id.isNotBlank() && !message.isOutsideSyncCore()) heldById.getOrPut(message.id) { message }
    }
    if (heldOrigin != null && heldOrigin.id.isNotBlank() && !heldOrigin.isOutsideSyncCore()) {
        heldById.getOrPut(heldOrigin.id) { heldOrigin }
    }
    if (heldById.isEmpty()) return this
    var changed = false
    var matchesHeldList = size == held.size
    val merged =
        ArrayList<RaftThreadMessageItem>(size).apply {
            for (index in this@withHeldFactsThroughSyncCore.indices) {
                val incoming = this@withHeldFactsThroughSyncCore[index]
                val known = heldById[incoming.id]
                val next =
                    if (known == null) {
                        incoming
                    } else {
                        known.mergedThroughSyncCore(incoming, kind, onCoreMergeCall = onCoreMergeCall)
                    }
                if (next !== incoming) changed = true
                if (matchesHeldList && next !== held[index]) matchesHeldList = false
                add(next)
            }
        }
    return when {
        matchesHeldList -> held
        changed -> merged
        else -> this
    }
}

/**
 * [mergedThroughSyncCore] over a held list (this list) against [incoming] page/resume copies, by id:
 * held rows absent from [incoming] stay untouched, local-send rows are skipped, and only ids present
 * in both go through core as `held.mergedThroughSyncCore(incomingCopy, kind)`. Returns this list
 * itself when no row changes.
 */
internal fun List<RaftThreadMessageItem>.withIncomingCopiesThroughSyncCore(
    incoming: List<RaftThreadMessageItem>,
    kind: ThreadIncomingCopy,
    onSeqConflict: ((messageId: String, conflict: MessageSeqConflict) -> Unit)? = null,
): List<RaftThreadMessageItem> {
    if (isEmpty() || incoming.isEmpty()) return this
    val incomingById = HashMap<String, RaftThreadMessageItem>(incoming.size * 4 / 3 + 1)
    for (message in incoming) {
        if (message.id.isNotBlank() && !message.isOutsideSyncCore()) {
            val previous = incomingById[message.id]
            incomingById[message.id] =
                if (previous == null) {
                    message
                } else {
                    previous.mergedThroughSyncCore(message, kind, onSeqConflict = onSeqConflict)
                }
        }
    }
    if (incomingById.isEmpty()) return this
    var changed = false
    val merged =
        ArrayList<RaftThreadMessageItem>(size).apply {
            for (held in this@withIncomingCopiesThroughSyncCore) {
                val incomingCopy =
                    if (held.id.isBlank() || held.isOutsideSyncCore()) null else incomingById[held.id]
                val next =
                    if (incomingCopy == null) {
                        held
                    } else {
                        held.mergedThroughSyncCore(incomingCopy, kind, onSeqConflict = onSeqConflict)
                    }
                if (next !== held) changed = true
                add(next)
            }
        }
    return if (changed) merged else this
}

/** Local sends (§2.1 of the plan): the same guard `withNewerServerCopiesFrom` uses. */
private fun RaftThreadMessageItem.isOutsideSyncCore(): Boolean =
    hasLocalSendState() || pendingSendContext != null || isTransientLocalSendingMessage()

internal const val ThreadMergeSyncCoreLogTag = "RaftThreadMerge"

/** D4: the held seq stayed; leave a trace instead of dropping the incoming seq silently. */
private fun reportThreadMergeSeqConflict(
    messageId: String,
    conflict: MessageSeqConflict,
    onSeqConflict: ((messageId: String, conflict: MessageSeqConflict) -> Unit)? = null,
) {
    raftLogWarn(
        ThreadMergeSyncCoreLogTag,
        "thread_merge_seq_conflict messageId=$messageId heldSeq=${conflict.heldSeq} incomingSeq=${conflict.incomingSeq}",
    )
    onSeqConflict?.invoke(messageId, conflict)
}

// ---- Item -> core snapshot ----------------------------------------------------------------------

private const val MessageCardRevisionKey = "messageCard.revision"
private const val MessageCardKeyPrefix = "messageCard."
private const val ActionCardKeyPrefix = "actionCard."

/**
 * The action card keys the canonical store keeps one-way (`withStoredActionCardKeys`), by their
 * screen metadata names (`actionCard.<name>`).
 */
private val ThreadMergeOneWayActionCardKeys =
    listOf(
        "sourceServerId",
        "targetServerName",
        "confirmationVersion",
        "presentationCard",
        "expiresAt",
        "requesterUserId",
        "requesterAgentId",
        "closedAt",
        "closedBy",
        "handledBy",
        "seatOutcome",
    )

private fun Map<String, String>.actionCardFactsOrNull(): ActionCardFacts? {
    if (isEmpty() || this["${ActionCardKeyPrefix}kind"] != "action-card") return null
    val card = actionCardFromMessageMetadata(this) ?: return null
    return ActionCardFacts(
        state = card.state,
        confirmationVersion = card.confirmationVersion,
        executedAt = card.executedAt,
        hasResult = card.presentationCard?.result != null,
        optionalKeys = ThreadMergeOneWayActionCardKeys.filterTo(HashSet()) { !this["$ActionCardKeyPrefix$it"].isNullOrBlank() },
    )
}

private fun String.resolvedAuthorIdOrNull(): String? =
    trim().takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }

private fun ExternalMentionSpan.toFact(): MentionSpanFact = MentionSpanFact(id = id, label = label, start = start, end = end)

private fun MentionSpanFact.toSpan(): ExternalMentionSpan = ExternalMentionSpan(id = id, label = label, start = start, end = end)

private fun RaftThreadMessageItem.completeness(): MessageFactCompleteness =
    if (activityPreviewSeed || activityPreviewTruncated) MessageFactCompleteness.PreviewStub else MessageFactCompleteness.CanonicalFull

/** The held copy: everything it carries is known. */
private fun RaftThreadMessageItem.toHeldLatticeSnapshot(): MessageLatticeSnapshot =
    MessageLatticeSnapshot(
        seq = seq,
        content = body,
        bodyRevision = bodyRevision?.toString(),
        cardRevision = metadata[MessageCardRevisionKey],
        editedAt = editedAt,
        deletedAt = deletedAt,
        authorId = authorId.resolvedAuthorIdOrNull(),
        threadId = threadChannelId,
        completeness = completeness(),
        truncated = activityPreviewTruncated,
        versionless = false,
        hiddenForMe = hiddenForMe,
        delegatedBy = delegatedBy?.id,
        hasReactions = reactions.isNotEmpty(),
        hasAttachments = attachments.isNotEmpty(),
        hasResolvedQuotes = resolvedQuotes != null || quoteStatuses != null,
        hasExternalMentionSpans = externalMentionSpans.isNotEmpty(),
        hasForwardBundle = forwardBundle != null,
        hasCommentRef = commentRef != null,
        deletedBy = deletedBy,
        systemSubtype = systemSubtype,
        actionCard = metadata.actionCardFactsOrNull(),
        externalMentionSpans = if (externalMentionSpans.isEmpty()) emptyList() else externalMentionSpans.map { it.toFact() },
        attachmentCommentCounts = if (attachments.isEmpty()) emptyMap() else attachments.associate { it.id to it.commentCount },
    )

/**
 * The incoming copy, with presence taken from [kind]. Whatever the kind, a copy without a delegated
 * label, mention spans or an action card omits them (durable frames never carry them): the held ones
 * stay unless the copy brings its own.
 */
private fun RaftThreadMessageItem.toIncomingLatticeSnapshot(kind: ThreadIncomingCopy): MessageLatticeSnapshot {
    val full = kind == ThreadIncomingCopy.FullRead
    return MessageLatticeSnapshot(
        seq = seq,
        content = if (full || isRetracted) body else body.ifBlank { null },
        bodyRevision = bodyRevision?.toString(),
        cardRevision = metadata[MessageCardRevisionKey],
        editedAt = editedAt,
        deletedAt = deletedAt,
        authorId = authorId.resolvedAuthorIdOrNull(),
        threadId = threadChannelId,
        completeness = completeness(),
        truncated = activityPreviewTruncated,
        versionless = false,
        hiddenForMe = hiddenForMe,
        delegatedBy = delegatedBy?.id,
        hasReactions = full || reactions.isNotEmpty(),
        hasAttachments = full || attachments.isNotEmpty(),
        hasResolvedQuotes = resolvedQuotes != null || quoteStatuses != null,
        hasExternalMentionSpans = externalMentionSpans.isNotEmpty(),
        hasForwardBundle = full || forwardBundle != null,
        hasCommentRef = full || commentRef != null,
        deletedBy = deletedBy,
        systemSubtype = systemSubtype,
        actionCard = metadata.actionCardFactsOrNull(),
        externalMentionSpans = if (externalMentionSpans.isEmpty()) null else externalMentionSpans.map { it.toFact() },
        attachmentCommentCounts =
            when {
                attachments.isNotEmpty() -> attachments.associate { it.id to it.commentCount }
                full -> emptyMap()
                else -> null
            },
    )
}

// ---- Core result -> item ------------------------------------------------------------------------

private val MessageLatticeMergeResult.keptHeldBody: Boolean
    get() =
        versionDecision == MessageVersionMergeDecision.KeepStored ||
            versionDecision == MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration

/**
 * [this] held copy and [incoming] combined by core's [result]. The facts (rows 1-10 of the plan's
 * field table) come from core; the screen's own fields (presentation, reply windows, Saved, tasks,
 * Activity seed flags) are the incoming copy's on a [ThreadIncomingCopy.FullRead] and today's realtime
 * overlay on a [ThreadIncomingCopy.SparsePatch].
 */
private fun RaftThreadMessageItem.withFactsFrom(
    incoming: RaftThreadMessageItem,
    kind: ThreadIncomingCopy,
    result: MessageLatticeMergeResult,
): RaftThreadMessageItem {
    val held = this
    val hidden = result.hiddenForMe == true
    if (kind == ThreadIncomingCopy.SparsePatch && result.rejectedWholeCopy) {
        return if (hidden && !held.hiddenForMe) held.asHiddenForMePlaceholder() else held
    }
    val keepsHeldBody = result.keptHeldBody
    val base = if (kind == ThreadIncomingCopy.FullRead) incoming else held.withSparseOverlay(incoming, keepsHeldBody = keepsHeldBody)
    val incomingMetadata =
        if (kind == ThreadIncomingCopy.SparsePatch) incoming.metadata.ifEmpty { held.metadata } else incoming.metadata
    val takesAuthor = result.acceptIncomingAuthorPresentation
    val merged =
        base.copy(
            // The author is immutable: only an unresolved author is filled, or the same identity refreshed.
            authorId = if (takesAuthor) base.authorId else held.authorId,
            authorName = if (takesAuthor) base.authorName else held.authorName,
            isOwn = if (takesAuthor) base.isOwn else held.isOwn,
            avatarLabel = if (takesAuthor) base.avatarLabel else held.avatarLabel,
            avatarWireValue = if (takesAuthor) base.avatarWireValue else held.avatarWireValue,
            seq = result.seq,
            body = result.content,
            bodyRevision =
                result.bodyRevision?.toLongOrNull()
                    ?: if (keepsHeldBody) held.bodyRevision else incoming.bodyRevision ?: held.bodyRevision,
            editedAt = result.editedAt,
            mentions = if (keepsHeldBody) held.mentions else base.mentions,
            resolvedQuotes = if (result.preserveStoredResolvedQuotes) held.resolvedQuotes else incoming.resolvedQuotes,
            quoteStatuses = if (result.preserveStoredResolvedQuotes) held.quoteStatuses else incoming.quoteStatuses,
            externalMentionSpans =
                result.externalMentionSpans?.let { facts ->
                    if (facts.isEmpty()) emptyList() else facts.map { it.toSpan() }
                } ?: base.externalMentionSpans,
            deletedAt = result.deletedAt,
            deletedBy = result.deletedBy,
            hiddenForMe = hidden,
            delegatedBy = pickDelegatedBy(held, incoming, result),
            systemSubtype = result.systemSubtype,
            threadChannelId = result.threadId,
            metadata = mergedMetadata(held, incoming, incomingMetadata, result),
            reactions = if (result.preserveStoredReactions) held.reactions else incoming.reactions,
            attachments =
                if (result.preserveStoredAttachments) {
                    held.attachments
                } else {
                    incoming.attachments.withCommentCounts(result.attachmentCommentCounts)
                },
            forwardBundle = if (result.preserveStoredForwardBundle) held.forwardBundle else incoming.forwardBundle,
            commentRef = if (result.preserveStoredCommentRef) held.commentRef else incoming.commentRef,
        )
    return if (hidden) merged.asHiddenForMePlaceholder() else merged.withoutRetractedContent()
}

/** The realtime overlay of the screen's own (non-fact) fields, as `mergeRealtimeUpdate` applies it. */
private fun RaftThreadMessageItem.withSparseOverlay(
    update: RaftThreadMessageItem,
    keepsHeldBody: Boolean,
): RaftThreadMessageItem {
    val acceptedIncomingBody = !keepsHeldBody && update.body.isNotBlank()
    return copy(
        authorId = update.authorId,
        authorName = update.authorName.takeUnless { it.isBlank() || it == update.authorId } ?: authorName,
        isOwn = update.isOwn,
        avatarLabel = update.avatarLabel.ifBlank { avatarLabel },
        avatarWireValue = update.avatarWireValue ?: avatarWireValue,
        timestampLabel = timestampLabel.ifBlank { update.timestampLabel },
        createdAtEpochMillis = createdAtEpochMillis ?: update.createdAtEpochMillis,
        messageType = update.messageType.ifBlank { messageType },
        systemEventType = update.systemEventType ?: systemEventType,
        activityPreviewTruncated = activityPreviewTruncated && !acceptedIncomingBody,
        activityPreviewLoadFailed = activityPreviewLoadFailed && !acceptedIncomingBody,
        activityPreviewSeed =
            activityPreviewSeed &&
                !acceptedIncomingBody &&
                update.metadata.isEmpty() &&
                update.forwardBundle == null &&
                update.attachments.isEmpty(),
        replyCount = maxOf(replyCount, update.replyCount),
        unreadReplyCount = maxOf(unreadReplyCount, update.unreadReplyCount),
        firstUnreadReplyMessageId = update.firstUnreadReplyMessageId ?: firstUnreadReplyMessageId,
        isThreadFollowed = isThreadFollowed || update.isThreadFollowed,
        isSaved = isSaved || update.isSaved,
        taskId = update.taskId ?: taskId,
        taskNumber = update.taskNumber ?: taskNumber,
        taskStatus = update.taskStatus ?: taskStatus,
        taskAssigneeKind = update.taskAssigneeKind ?: taskAssigneeKind,
        taskAssigneeId = update.taskAssigneeId ?: taskAssigneeId,
        taskAssigneeName = update.taskAssigneeName ?: taskAssigneeName,
        mutableUntil = update.mutableUntil ?: mutableUntil,
        voiceCallId = update.voiceCallId ?: voiceCallId,
    )
}

/** The delegated label core chose, as the object of the copy it came from. */
private fun pickDelegatedBy(
    held: RaftThreadMessageItem,
    incoming: RaftThreadMessageItem,
    result: MessageLatticeMergeResult,
): MessageDelegatedBy? =
    when (val id = result.delegatedBy) {
        null -> null
        else ->
            if (!result.rejectedWholeCopy && incoming.delegatedBy?.id == id) {
                incoming.delegatedBy
            } else {
                held.delegatedBy?.takeIf { it.id == id } ?: incoming.delegatedBy
            }
    }

/**
 * The metadata after the card rules: a refused copy keeps the held metadata; an older message card
 * revision keeps the held `messageCard.*` keys; the action card follows [ActionCardMergeOutcome].
 */
private fun mergedMetadata(
    held: RaftThreadMessageItem,
    incoming: RaftThreadMessageItem,
    incomingMetadata: Map<String, String>,
    result: MessageLatticeMergeResult,
): Map<String, String> {
    if (result.rejectedWholeCopy) return held.metadata
    val withMessageCard =
        if (result.rejectedByOlderCardRevision) {
            incomingMetadata.filterKeys { !it.startsWith(MessageCardKeyPrefix) } +
                held.metadata.filterKeys { it.startsWith(MessageCardKeyPrefix) }
        } else {
            incomingMetadata
        }
    return when (result.actionCardOutcome) {
        ActionCardMergeOutcome.NoCard, ActionCardMergeOutcome.TakeIncoming -> withMessageCard
        ActionCardMergeOutcome.KeepHeld ->
            if (withMessageCard === held.metadata) withMessageCard else withMessageCard.withHeldActionCardKeys(held.metadata)
        ActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys -> {
            val kept =
                result.heldActionCardOptionalKeys
                    .mapNotNull { name -> held.metadata["$ActionCardKeyPrefix$name"]?.let { "$ActionCardKeyPrefix$name" to it } }
                    .toMap()
            if (kept.isEmpty()) withMessageCard else withMessageCard + kept
        }
    }.let { metadata ->
        when {
            metadata === incoming.metadata -> incoming.metadata
            metadata == incoming.metadata -> incoming.metadata
            else -> metadata
        }
    }
}

private fun List<RaftThreadAttachmentItem>.withCommentCounts(counts: Map<String, Int>?): List<RaftThreadAttachmentItem> {
    if (counts.isNullOrEmpty() || isEmpty()) return this
    var changed = false
    val merged =
        map { attachment ->
            val count = counts[attachment.id]
            if (count == null || count == attachment.commentCount) {
                attachment
            } else {
                changed = true
                attachment.copy(commentCount = count)
            }
        }
    return if (changed) merged else this
}
