package build.raft.messagesync.core

/**
 * Pure-common single-message incoming merge lattice (`mergeMessageLattice`), unifying:
 * - Version-First Merge Lattice ([evaluateVersionFirstMerge]: tombstone > `bodyRevision` >
 *   `editedAt`/`updatedAt` text-diff guard > completeness)
 * - RFC 082 `cardRevision` monotonic precedence (older card revision never overwrites newer held card)
 * - Terminal Action Card regression guard (`slock#16473` / `dm:@artin:#195`: terminal states
 *   `executed`, `closed`, `withdrawn`, `expired`, `declined` never regress to non-terminal states
 *   unless a reconfirmation bumps `confirmationVersion` strictly higher)
 * - Non-body `threadId` evolution ([evaluateThreadIdNonBodyEvolution])
 * - Immutable (`seq`, `createdAt`, `authorId`), view-private (`isSaved`, `isThreadFollowed`,
 *   `hiddenForMe`, `unreadReplyCount`, `firstUnreadReplyMessageId`), and sticky/body-coupled field
 *   preservation (`reactions`, `attachments`, `resolvedQuotes`, `externalMentionSpans`,
 *   `forwardBundle`, `commentRef`, `taskMetadata`, `delegatedBy`)
 *
 * Strictly pure `kotlin-stdlib` (zero Android, iOS, Compose, SQLDelight, Coroutines, or
 * Serialization imports), shared 1:1 between Mobile and Web (`mergeIncomingMessage` shadow).
 */

/**
 * Normalizes a non-negative canonical decimal integer string (e.g. `"0"` -> `"0"`, `"0012"` -> `"12"`).
 * Returns null for blank, negative, or non-ASCII-digit inputs.
 */
fun normalizeNonNegativeDecimalRevision(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.all { it in '0'..'9' }) return null
    val stripped = trimmed.trimStart('0')
    return if (stripped.isEmpty()) "0" else stripped
}

/**
 * Arbitrary-precision numeric comparison of canonical non-negative decimal strings
 * (e.g. `"0" < "1"`, `"10" > "9"`, `"18446744073709551615" > "9007199254740993"`).
 */
fun compareNonNegativeDecimalRevision(a: String, b: String): Int {
    val normA = requireNotNull(normalizeNonNegativeDecimalRevision(a)) { "Non-canonical revision: '$a'" }
    val normB = requireNotNull(normalizeNonNegativeDecimalRevision(b)) { "Non-canonical revision: '$b'" }
    val lengthDiff = normA.length.compareTo(normB.length)
    if (lengthDiff != 0) return lengthDiff
    return normA.compareTo(normB)
}

/**
 * True when [state] is a terminal Action Card lifecycle state (`executed`, `closed`, `withdrawn`,
 * `expired`, or `declined`).
 */
fun isTerminalActionCardState(state: String?): Boolean =
    when (state?.trim()?.lowercase()) {
        "executed", "closed", "withdrawn", "expired", "declined" -> true
        else -> false
    }

/**
 * True when [storedState] is a terminal Action Card state and [incomingState] would regress it to
 * a non-terminal state (such as `prepared` or `frozen`), unless an explicit reconfirmation bumped
 * [incomingConfirmationVersion] strictly above [storedConfirmationVersion].
 */
fun isRegressingActionCardState(
    storedState: String?,
    incomingState: String?,
    storedConfirmationVersion: Int? = null,
    incomingConfirmationVersion: Int? = null,
): Boolean {
    val cleanStored = storedState?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val cleanIncoming = incomingState?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (!isTerminalActionCardState(cleanStored) || isTerminalActionCardState(cleanIncoming)) {
        return false
    }
    if (
        storedConfirmationVersion != null &&
        incomingConfirmationVersion != null &&
        storedConfirmationVersion >= 0 &&
        incomingConfirmationVersion > storedConfirmationVersion
    ) {
        return false
    }
    return true
}

/**
 * Flat, wire-agnostic message snapshot for [mergeMessageLattice].
 * Nullable fields represent omitted keys on a partial/sparse incoming update (`Partial<Message>`).
 */
data class MessageLatticeSnapshot(
    val seq: Long? = null,
    val content: String? = null,
    val bodyRevision: String? = null,
    val cardRevision: String? = null,
    val editedAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
    val createdAt: String? = null,
    val authorId: String? = null,
    val threadId: String? = null,
    val completeness: MessageFactCompleteness = MessageFactCompleteness.CanonicalFull,
    val truncated: Boolean = false,
    val versionless: Boolean? = null,
    val actionCardState: String? = null,
    val actionCardConfirmationVersion: Int? = null,
    val isSaved: Boolean? = null,
    val isThreadFollowed: Boolean? = null,
    val hiddenForMe: Boolean? = null,
    val replyCount: Int? = null,
    val unreadReplyCount: Int? = null,
    val firstUnreadReplyMessageId: String? = null,
    val delegatedBy: String? = null,
    val hasActionCard: Boolean = actionCardState != null || cardRevision != null,
    val hasReactions: Boolean = false,
    val hasAttachments: Boolean = false,
    val hasResolvedQuotes: Boolean = false,
    val hasExternalMentionSpans: Boolean = false,
    val hasForwardBundle: Boolean = false,
    val hasCommentRef: Boolean = false,
    val hasTaskMetadata: Boolean = false,
)

/**
 * Deterministic outcome produced by [mergeMessageLattice], containing both the resolved scalar
 * fields and explicit preservation directives for nested client objects (reactions, attachments,
 * action card payload, quotes, mention spans, forward bundle, comment ref, task metadata).
 */
data class MessageLatticeMergeResult(
    val versionDecision: MessageVersionMergeDecision,
    val bodyChanged: Boolean,
    val needsFullHydration: Boolean,
    val deletePreview: Boolean,
    val rejectedByOlderCardRevision: Boolean,
    val blockedActionCardRegression: Boolean,
    val acceptIncomingAuthorPresentation: Boolean,
    val seq: Long?,
    val content: String,
    val bodyRevision: String?,
    val cardRevision: String?,
    val editedAt: String?,
    val updatedAt: String?,
    val deletedAt: String?,
    val createdAt: String?,
    val authorId: String?,
    val threadId: String?,
    val stalePreviewThreadIdToDelete: String?,
    val actionCardState: String?,
    val actionCardConfirmationVersion: Int?,
    val isSaved: Boolean?,
    val isThreadFollowed: Boolean?,
    val hiddenForMe: Boolean?,
    val replyCount: Int?,
    val unreadReplyCount: Int?,
    val firstUnreadReplyMessageId: String?,
    val delegatedBy: String?,
    val preserveStoredActionCard: Boolean,
    val preserveStoredReactions: Boolean,
    val preserveStoredAttachments: Boolean,
    val preserveStoredResolvedQuotes: Boolean,
    val preserveStoredExternalMentionSpans: Boolean,
    val preserveStoredForwardBundle: Boolean,
    val preserveStoredCommentRef: Boolean,
    val preserveStoredTaskMetadata: Boolean,
)

private fun String?.cleanOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

private fun MessageLatticeSnapshot.toVersionSnapshot(): MessageVersionSnapshot {
    val cleanDeleted = normalizeCanonicalRetraction(deletedAt)
    val cleanBodyRev = normalizeCanonicalBodyRevision(bodyRevision)
    val cleanEdited = normalizeCanonicalTimestamp(editedAt)
    val cleanUpdated = normalizeCanonicalTimestamp(updatedAt)
    val effectiveVersionless =
        versionless ?: (cleanDeleted == null && cleanBodyRev == null && cleanEdited == null && cleanUpdated == null)
    return MessageVersionSnapshot(
        deletedAt = cleanDeleted,
        bodyRevision = cleanBodyRev,
        editedAt = cleanEdited,
        updatedAt = cleanUpdated,
        content = content ?: "",
        completeness = completeness,
        truncated = truncated,
        versionless = effectiveVersionless,
    )
}

/**
 * Evaluates a single-message merge between an optional [stored] copy and an [incoming] copy
 * (full read, realtime event, or sparse `Partial<Message>` patch).
 */
fun mergeMessageLattice(
    stored: MessageLatticeSnapshot?,
    incoming: MessageLatticeSnapshot,
): MessageLatticeMergeResult {
    val incomingVersion = incoming.toVersionSnapshot()
    val incomingBodyRev = incomingVersion.bodyRevision
    val incomingCardRev = normalizeNonNegativeDecimalRevision(incoming.cardRevision)
    val incomingDeleted = incomingVersion.deletedAt
    val incomingEdited = incomingVersion.editedAt
    val incomingUpdated = incomingVersion.updatedAt
    val incomingCreated = normalizeCanonicalTimestamp(incoming.createdAt)
    val incomingAuthor = incoming.authorId.cleanOrNull()
    val incomingThreadId = incoming.threadId.cleanOrNull()
    val incomingActionState = incoming.actionCardState.cleanOrNull()
    val incomingActionConfVer = incoming.actionCardConfirmationVersion?.takeIf { it >= 0 }
    val incomingFirstUnread = incoming.firstUnreadReplyMessageId.cleanOrNull()
    val incomingDelegatedBy = incoming.delegatedBy.cleanOrNull()

    if (stored == null) {
        val decision = evaluateVersionFirstMerge(stored = null, incoming = incomingVersion)
        val accept = decision as MessageVersionMergeDecision.AcceptIncoming
        return MessageLatticeMergeResult(
            versionDecision = decision,
            bodyChanged = true,
            needsFullHydration = accept.needsFullHydration,
            deletePreview = accept.deletePreview,
            rejectedByOlderCardRevision = false,
            blockedActionCardRegression = false,
            acceptIncomingAuthorPresentation = incomingAuthor != null,
            seq = incoming.seq,
            content = incoming.content ?: "",
            bodyRevision = incomingBodyRev,
            cardRevision = incomingCardRev,
            editedAt = incomingEdited,
            updatedAt = incomingUpdated,
            deletedAt = incomingDeleted,
            createdAt = incomingCreated,
            authorId = incomingAuthor,
            threadId = incomingThreadId,
            stalePreviewThreadIdToDelete = null,
            actionCardState = incomingActionState,
            actionCardConfirmationVersion = incomingActionConfVer,
            isSaved = incoming.isSaved,
            isThreadFollowed = incoming.isThreadFollowed,
            hiddenForMe = incoming.hiddenForMe,
            replyCount = incoming.replyCount,
            unreadReplyCount = incoming.unreadReplyCount,
            firstUnreadReplyMessageId = incomingFirstUnread,
            delegatedBy = incomingDelegatedBy,
            preserveStoredActionCard = false,
            preserveStoredReactions = false,
            preserveStoredAttachments = false,
            preserveStoredResolvedQuotes = false,
            preserveStoredExternalMentionSpans = false,
            preserveStoredForwardBundle = false,
            preserveStoredCommentRef = false,
            preserveStoredTaskMetadata = false,
        )
    }

    val storedVersion = stored.toVersionSnapshot()
    val storedBodyRev = storedVersion.bodyRevision
    val storedCardRev = normalizeNonNegativeDecimalRevision(stored.cardRevision)
    val storedDeleted = storedVersion.deletedAt
    val storedEdited = storedVersion.editedAt
    val storedUpdated = storedVersion.updatedAt
    val storedCreated = normalizeCanonicalTimestamp(stored.createdAt)
    val storedAuthor = stored.authorId.cleanOrNull()
    val storedActionState = stored.actionCardState.cleanOrNull()
    val storedActionConfVer = stored.actionCardConfirmationVersion?.takeIf { it >= 0 }
    val storedFirstUnread = stored.firstUnreadReplyMessageId.cleanOrNull()
    val storedDelegatedBy = stored.delegatedBy.cleanOrNull()
    val storedContent = stored.content ?: ""
    val storedHasCard = stored.hasActionCard || storedActionState != null || storedCardRev != null
    val incomingHasCard = incoming.hasActionCard || incomingActionState != null || incomingCardRev != null

    val rawVersionDecision = evaluateVersionFirstMerge(stored = storedVersion, incoming = incomingVersion)

    val isStoredTombstone = storedDeleted != null
    val isIncomingTombstone = incomingDeleted != null
    val isNewTombstone = !isStoredTombstone && isIncomingTombstone
    val isTombstoneRejection = isStoredTombstone && !isIncomingTombstone

    // RFC 082 cardRevision precedence: an older card revision never replaces a newer one held.
    val cardRevCmp =
        if (storedCardRev != null && incomingCardRev != null) {
            compareNonNegativeDecimalRevision(incomingCardRev, storedCardRev)
        } else {
            null
        }
    val rejectedByOlderCardRevision =
        !isNewTombstone && !isStoredTombstone && cardRevCmp != null && cardRevCmp < 0

    val bodyRevCmp =
        if (storedBodyRev != null && incomingBodyRev != null) {
            compareCanonicalBodyRevision(incomingBodyRev, storedBodyRev)
        } else {
            null
        }
    val isStrictlyNewerBodyRevision = bodyRevCmp != null && bodyRevCmp > 0

    val effectiveVersionDecision =
        if (rejectedByOlderCardRevision && !isStrictlyNewerBodyRevision) {
            MessageVersionMergeDecision.KeepStored
        } else {
            rawVersionDecision
        }

    // Terminal Action Card regression guard (slock#16473 / dm:@artin:#195).
    val blockedActionCardRegression =
        !isTombstoneRejection &&
            isRegressingActionCardState(
                storedState = storedActionState,
                incomingState = incomingActionState,
                storedConfirmationVersion = storedActionConfVer,
                incomingConfirmationVersion = incomingActionConfVer,
            )

    val incomingAdvancesCard =
        when {
            isTombstoneRejection -> false
            rejectedByOlderCardRevision -> false
            blockedActionCardRegression -> false
            !incomingHasCard -> false
            cardRevCmp != null && cardRevCmp > 0 -> true
            !isTerminalActionCardState(storedActionState) && isTerminalActionCardState(incomingActionState) -> true
            effectiveVersionDecision !is MessageVersionMergeDecision.KeepStored -> true
            else -> false
        }

    val preserveStoredActionCard = storedHasCard && !incomingAdvancesCard
    val effectiveCardRevision =
        if (incomingAdvancesCard) {
            incomingCardRev ?: storedCardRev
        } else {
            storedCardRev
        }
    val effectiveActionCardState =
        if (incomingAdvancesCard) {
            incomingActionState ?: storedActionState
        } else {
            storedActionState
        }
    val effectiveActionCardConfirmationVersion =
        if (incomingAdvancesCard) {
            listOfNotNull(storedActionConfVer, incomingActionConfVer).maxOrNull()
        } else {
            storedActionConfVer
        }

    val effectiveContent: String
    val effectiveBodyRevision: String?
    val effectiveEditedAt: String?
    val effectiveUpdatedAt: String?
    val effectiveDeletedAt: String?
    val needsFullHydration: Boolean
    val deletePreview: Boolean

    when (effectiveVersionDecision) {
        MessageVersionMergeDecision.KeepStored -> {
            effectiveContent = storedContent
            effectiveBodyRevision = storedBodyRev
            effectiveEditedAt = storedEdited
            effectiveUpdatedAt = storedUpdated
            effectiveDeletedAt = storedDeleted
            needsFullHydration = false
            deletePreview = false
        }

        is MessageVersionMergeDecision.AcceptIncoming -> {
            effectiveContent = if (incoming.content != null) incoming.content else storedContent
            effectiveBodyRevision = incomingBodyRev ?: storedBodyRev
            effectiveEditedAt = incomingEdited ?: storedEdited
            effectiveUpdatedAt = incomingUpdated ?: storedUpdated
            effectiveDeletedAt = incomingDeleted ?: storedDeleted
            needsFullHydration = effectiveVersionDecision.needsFullHydration
            deletePreview = effectiveVersionDecision.deletePreview
        }

        MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> {
            effectiveContent = storedContent
            effectiveBodyRevision = storedBodyRev
            effectiveEditedAt = storedEdited
            effectiveUpdatedAt = storedUpdated
            effectiveDeletedAt = storedDeleted
            needsFullHydration = true
            deletePreview = false
        }

        MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate -> {
            effectiveContent = if (incoming.content != null) incoming.content else storedContent
            effectiveBodyRevision = incomingBodyRev ?: storedBodyRev
            effectiveEditedAt = incomingEdited ?: storedEdited
            effectiveUpdatedAt = incomingUpdated ?: storedUpdated
            effectiveDeletedAt = storedDeleted
            needsFullHydration = true
            deletePreview = false
        }

        is MessageVersionMergeDecision.MergeSameVersion -> {
            effectiveContent =
                if (effectiveVersionDecision.incomingWinsBody && incoming.content != null) {
                    incoming.content
                } else {
                    storedContent
                }
            effectiveBodyRevision = incomingBodyRev ?: storedBodyRev
            effectiveEditedAt = incomingEdited ?: storedEdited
            effectiveUpdatedAt = incomingUpdated ?: storedUpdated
            effectiveDeletedAt = incomingDeleted ?: storedDeleted
            needsFullHydration = false
            deletePreview = effectiveVersionDecision.deletePreview
        }
    }

    val bodyChanged = effectiveContent != storedContent
    val staleBodyAndMetadata = effectiveVersionDecision is MessageVersionMergeDecision.KeepStored

    // Non-body threadId evolution (RFC v9 §7): allowed unless rejected by tombstone, older card
    // revision, or strictly older bodyRevision.
    val allowThreadIdEvolution =
        !isTombstoneRejection &&
            !rejectedByOlderCardRevision &&
            (bodyRevCmp == null || bodyRevCmp >= 0)
    val threadIdOutcome =
        if (allowThreadIdEvolution) {
            evaluateThreadIdNonBodyEvolution(
                storedThreadId = stored.threadId,
                incomingThreadId = incoming.threadId,
            )
        } else {
            ThreadIdEvolutionOutcome(
                effectiveThreadId = stored.threadId.cleanOrNull(),
                stalePreviewThreadIdToDelete = null,
                needsFullHydration = false,
            )
        }

    // Immutable & view-private / sticky field resolution.
    val effectiveSeq =
        when {
            stored.seq != null && stored.seq > 0L -> stored.seq
            !staleBodyAndMetadata && incoming.seq != null -> incoming.seq
            else -> stored.seq
        }
    val effectiveCreatedAt = storedCreated ?: if (!staleBodyAndMetadata) incomingCreated else null
    val acceptIncomingAuthorPresentation =
        !staleBodyAndMetadata &&
            incomingAuthor != null &&
            (storedAuthor == null || storedAuthor == incomingAuthor)
    val effectiveAuthorId = storedAuthor ?: if (acceptIncomingAuthorPresentation) incomingAuthor else null

    val effectiveIsSaved =
        if (staleBodyAndMetadata) stored.isSaved else (incoming.isSaved ?: stored.isSaved)
    val effectiveIsThreadFollowed =
        if (staleBodyAndMetadata) stored.isThreadFollowed else (incoming.isThreadFollowed ?: stored.isThreadFollowed)
    val effectiveHiddenForMe =
        if (staleBodyAndMetadata) stored.hiddenForMe else (incoming.hiddenForMe ?: stored.hiddenForMe)
    val effectiveReplyCount =
        if (staleBodyAndMetadata) stored.replyCount else (incoming.replyCount ?: stored.replyCount)
    val effectiveUnreadReplyCount =
        if (staleBodyAndMetadata) stored.unreadReplyCount else (incoming.unreadReplyCount ?: stored.unreadReplyCount)
    val effectiveFirstUnread =
        if (staleBodyAndMetadata) storedFirstUnread else (incomingFirstUnread ?: storedFirstUnread)
    val effectiveDelegatedBy =
        if (staleBodyAndMetadata) storedDelegatedBy else (incomingDelegatedBy ?: storedDelegatedBy)

    val preserveStoredReactions =
        stored.hasReactions && (staleBodyAndMetadata || !incoming.hasReactions)
    val preserveStoredAttachments =
        stored.hasAttachments && (staleBodyAndMetadata || !incoming.hasAttachments)
    val preserveStoredForwardBundle =
        stored.hasForwardBundle && (staleBodyAndMetadata || !incoming.hasForwardBundle)
    val preserveStoredCommentRef =
        stored.hasCommentRef && (staleBodyAndMetadata || !incoming.hasCommentRef)
    val preserveStoredTaskMetadata =
        stored.hasTaskMetadata && (staleBodyAndMetadata || !incoming.hasTaskMetadata)
    // Body-coupled sticky fields (slock#17299): preserved on sparse patches only while body text is unchanged.
    val preserveStoredResolvedQuotes =
        stored.hasResolvedQuotes && (staleBodyAndMetadata || (!incoming.hasResolvedQuotes && !bodyChanged))
    val preserveStoredExternalMentionSpans =
        stored.hasExternalMentionSpans && (staleBodyAndMetadata || (!incoming.hasExternalMentionSpans && !bodyChanged))

    return MessageLatticeMergeResult(
        versionDecision = effectiveVersionDecision,
        bodyChanged = bodyChanged,
        needsFullHydration = needsFullHydration,
        deletePreview = deletePreview,
        rejectedByOlderCardRevision = rejectedByOlderCardRevision,
        blockedActionCardRegression = blockedActionCardRegression,
        acceptIncomingAuthorPresentation = acceptIncomingAuthorPresentation,
        seq = effectiveSeq,
        content = effectiveContent,
        bodyRevision = effectiveBodyRevision,
        cardRevision = effectiveCardRevision,
        editedAt = effectiveEditedAt,
        updatedAt = effectiveUpdatedAt,
        deletedAt = effectiveDeletedAt,
        createdAt = effectiveCreatedAt,
        authorId = effectiveAuthorId,
        threadId = threadIdOutcome.effectiveThreadId,
        stalePreviewThreadIdToDelete = threadIdOutcome.stalePreviewThreadIdToDelete,
        actionCardState = effectiveActionCardState,
        actionCardConfirmationVersion = effectiveActionCardConfirmationVersion,
        isSaved = effectiveIsSaved,
        isThreadFollowed = effectiveIsThreadFollowed,
        hiddenForMe = effectiveHiddenForMe,
        replyCount = effectiveReplyCount,
        unreadReplyCount = effectiveUnreadReplyCount,
        firstUnreadReplyMessageId = effectiveFirstUnread,
        delegatedBy = effectiveDelegatedBy,
        preserveStoredActionCard = preserveStoredActionCard,
        preserveStoredReactions = preserveStoredReactions,
        preserveStoredAttachments = preserveStoredAttachments,
        preserveStoredResolvedQuotes = preserveStoredResolvedQuotes,
        preserveStoredExternalMentionSpans = preserveStoredExternalMentionSpans,
        preserveStoredForwardBundle = preserveStoredForwardBundle,
        preserveStoredCommentRef = preserveStoredCommentRef,
        preserveStoredTaskMetadata = preserveStoredTaskMetadata,
    )
}
