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
 * - Immutable (`seq`, `createdAt`, `authorId`, `systemSubtype`), one-way (`deletedAt`/`deletedBy`,
 *   `hiddenForMe`), view-private (`isSaved`, `isThreadFollowed`, `unreadReplyCount`,
 *   `firstUnreadReplyMessageId`), and sticky/body-coupled field preservation (`reactions`,
 *   `attachments`, `resolvedQuotes`, `externalMentionSpans`, `forwardBundle`, `commentRef`,
 *   `taskMetadata`, `delegatedBy`)
 * - The thread screen's per-message rules (#378 step 0, Tenny's D1-D4): the whole action card rule
 *   ([mergeActionCardFacts]), slice-checked mention spans ([mergeMentionSpans]), attachment comment
 *   counts, D3's narrow older-body rule ([MessageLatticeMergeResult.keptHeldBodyForOlderRevision]) and
 *   D4's seq conflict ([MessageLatticeMergeResult.seqConflict])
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
 * [incomingConfirmationVersion] strictly above [storedConfirmationVersion] (D1). Both copies must
 * carry a version (web slock#18926): a copy without one never reopens an ended card.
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
    /** Who retracted it (`author` / `owner`); sticky like [deletedAt]. */
    val deletedBy: String? = null,
    /** Server-authored system row subtype (`worker.ended`, ...); immutable once known. */
    val systemSubtype: String? = null,
    /**
     * The action card's facts. When set, it drives the card rule ([mergeActionCardFacts]) instead of
     * [actionCardState] / [actionCardConfirmationVersion].
     */
    val actionCard: ActionCardFacts? = null,
    /** External mention spans; null when the copy omits them (a sparse patch, a durable frame). */
    val externalMentionSpans: List<MentionSpanFact>? = null,
    /** Comment counts by attachment id; null when the copy omits its attachments. */
    val attachmentCommentCounts: Map<String, Int>? = null,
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
    /**
     * The whole incoming copy is refused (a retracted held copy, an older card revision, or a copy the
     * version lattice ranks below the held one for a reason other than an older body): only
     * one-way facts may still come from it (`hiddenForMe`, an empty `seq`, `systemSubtype`).
     */
    val rejectedWholeCopy: Boolean = false,
    /**
     * D3: the incoming body is older (`bodyRevision`, or `editedAt` when either side lacks a revision).
     * The held body and the fields tied to it stay; every other field follows its own rule.
     */
    val keptHeldBodyForOlderRevision: Boolean = false,
    val deletedBy: String? = null,
    val systemSubtype: String? = null,
    /** The action card rule's outcome ([mergeActionCardFacts]); [ActionCardMergeOutcome.NoCard] without cards. */
    val actionCardOutcome: ActionCardMergeOutcome = ActionCardMergeOutcome.NoCard,
    /** Held optional card keys to copy onto the incoming card ([ActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys]). */
    val heldActionCardOptionalKeys: Set<String> = emptySet(),
    /** The incoming card has the held terminal state but lacks its `executedAt` or result (#6746). */
    val olderSameStateActionCard: Boolean = false,
    /** Spans after the slice-checked merge; null when neither copy modelled spans. */
    val externalMentionSpans: List<MentionSpanFact>? = null,
    val attachmentCommentCounts: Map<String, Int>? = null,
    /** D4: both copies carry a different `seq`; the held one stays and the caller reports this. */
    val seqConflict: MessageSeqConflict? = null,
)

private fun String?.cleanOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

/** [MessageLatticeSnapshot.actionCard], else the card the legacy state fields describe, else null. */
private fun MessageLatticeSnapshot.actionCardFactsOrNull(): ActionCardFacts? =
    actionCard
        ?: actionCardState.cleanOrNull()?.let { state ->
            ActionCardFacts(state = state, confirmationVersion = actionCardConfirmationVersion)
        }

private fun Long?.knownSeqOrNull(): Long? = this?.takeIf { it > 0L }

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
    val incomingActionState = incoming.actionCardFactsOrNull()?.state.cleanOrNull()
    val incomingActionConfVer = incoming.actionCardFactsOrNull()?.confirmationVersion?.takeIf { it >= 0 }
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
            deletedBy = incoming.deletedBy.cleanOrNull(),
            systemSubtype = incoming.systemSubtype.cleanOrNull(),
            actionCardOutcome = mergeActionCardFacts(held = null, incoming = incoming.actionCardFactsOrNull()).outcome,
            externalMentionSpans = incoming.externalMentionSpans,
            attachmentCommentCounts = incoming.attachmentCommentCounts,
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
    val storedCardFacts = stored.actionCardFactsOrNull()
    val incomingCardFacts = incoming.actionCardFactsOrNull()
    val storedActionState = storedCardFacts?.state.cleanOrNull()
    val storedActionConfVer = storedCardFacts?.confirmationVersion?.takeIf { it >= 0 }
    val storedFirstUnread = stored.firstUnreadReplyMessageId.cleanOrNull()
    val storedDelegatedBy = stored.delegatedBy.cleanOrNull()
    val storedContent = stored.content ?: ""
    val storedHasCard = stored.hasActionCard || storedCardFacts != null || storedCardRev != null
    val incomingHasCard = incoming.hasActionCard || incomingCardFacts != null || incomingCardRev != null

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

    // D3 (Tenny, #378): an older body keeps the held body and the fields tied to it; every other field
    // of the copy follows its own rule. Older means a lower bodyRevision, or an older editedAt when
    // either side lacks a revision. Any other reason the lattice keeps the stored copy refuses it whole.
    val incomingEditedIsOlder =
        bodyRevCmp == null &&
            run {
                val storedMs = parseIso8601EpochMillisOrNull(storedEdited)
                val incomingMs = parseIso8601EpochMillisOrNull(incomingEdited)
                storedMs != null && incomingMs != null && incomingMs < storedMs
            }
    val keptHeldBodyForOlderRevision =
        effectiveVersionDecision is MessageVersionMergeDecision.KeepStored &&
            !isTombstoneRejection &&
            !rejectedByOlderCardRevision &&
            ((bodyRevCmp != null && bodyRevCmp < 0) || incomingEditedIsOlder)

    // #6746: the same terminal state without the server's executedAt or result is an older copy.
    val olderSameStateActionCard =
        !blockedActionCardRegression &&
            storedCardFacts != null &&
            incomingCardFacts != null &&
            mergeActionCardFacts(storedCardFacts, incomingCardFacts).olderSameStateCopy

    val incomingHasHigherConfirmationVersion =
        storedActionConfVer != null &&
            incomingActionConfVer != null &&
            incomingActionConfVer > storedActionConfVer
    val incomingAdvancesCard =
        when {
            isTombstoneRejection -> false
            rejectedByOlderCardRevision -> false
            blockedActionCardRegression -> false
            olderSameStateActionCard -> false
            !incomingHasCard -> false
            cardRevCmp != null && cardRevCmp > 0 -> true
            !isTerminalActionCardState(storedActionState) && isTerminalActionCardState(incomingActionState) -> true
            effectiveVersionDecision !is MessageVersionMergeDecision.KeepStored -> true
            // #378 step 1 carry-over (Tenny #380): an older-body copy cannot move a card between two
            // open states (e.g. held `frozen` -> incoming `prepared`) without a higher cardRevision or
            // confirmationVersion.
            keptHeldBodyForOlderRevision -> !storedHasCard || incomingHasHigherConfirmationVersion
            else -> false
        }
    val actionCardFactsMerge =
        if (incomingAdvancesCard) {
            mergeActionCardFacts(storedCardFacts, incomingCardFacts)
        } else {
            ActionCardFactsMerge(
                outcome = if (storedCardFacts != null) ActionCardMergeOutcome.KeepHeld else ActionCardMergeOutcome.NoCard,
                blockedRegression = blockedActionCardRegression,
                olderSameStateCopy = olderSameStateActionCard,
            )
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
    // The whole copy is refused (D3 narrows this to body fields when only the body is older).
    val staleBodyAndMetadata =
        effectiveVersionDecision is MessageVersionMergeDecision.KeepStored && !keptHeldBodyForOlderRevision
    val staleBody = effectiveVersionDecision is MessageVersionMergeDecision.KeepStored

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
    // D4: seq is immutable once known; an empty held seq may be filled; a different incoming seq is
    // reported (seqConflict), never taken and never dropped silently.
    val storedKnownSeq = stored.seq.knownSeqOrNull()
    val incomingKnownSeq = incoming.seq.knownSeqOrNull()
    val effectiveSeq =
        when {
            storedKnownSeq != null -> storedKnownSeq
            incomingKnownSeq != null -> incomingKnownSeq
            else -> stored.seq
        }
    val seqConflict =
        if (storedKnownSeq != null && incomingKnownSeq != null && storedKnownSeq != incomingKnownSeq) {
            MessageSeqConflict(heldSeq = storedKnownSeq, incomingSeq = incomingKnownSeq)
        } else {
            null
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
    // D2: delete for me is one-way (slock has no unhide route): any copy saying hidden keeps it hidden.
    val effectiveHiddenForMe =
        when {
            stored.hiddenForMe == true || incoming.hiddenForMe == true -> true
            staleBodyAndMetadata -> stored.hiddenForMe
            else -> incoming.hiddenForMe ?: stored.hiddenForMe
        }
    val effectiveReplyCount =
        if (staleBodyAndMetadata) stored.replyCount else (incoming.replyCount ?: stored.replyCount)
    val effectiveUnreadReplyCount =
        if (staleBodyAndMetadata) stored.unreadReplyCount else (incoming.unreadReplyCount ?: stored.unreadReplyCount)
    val effectiveFirstUnread =
        if (staleBodyAndMetadata) storedFirstUnread else (incomingFirstUnread ?: storedFirstUnread)
    val effectiveDelegatedBy =
        if (staleBodyAndMetadata) storedDelegatedBy else (incomingDelegatedBy ?: storedDelegatedBy)

    // A refused copy brings no aggregate back, even one the held copy lacks (a retracted message has
    // no reactions or attachments): "preserve stored" then means keep the held value, empty or not.
    val preserveStoredReactions =
        staleBodyAndMetadata || (stored.hasReactions && !incoming.hasReactions)
    val preserveStoredAttachments =
        staleBodyAndMetadata || (stored.hasAttachments && !incoming.hasAttachments)
    val preserveStoredForwardBundle =
        staleBodyAndMetadata || (stored.hasForwardBundle && !incoming.hasForwardBundle)
    val preserveStoredCommentRef =
        staleBodyAndMetadata || (stored.hasCommentRef && !incoming.hasCommentRef)
    val preserveStoredTaskMetadata =
        staleBodyAndMetadata || (stored.hasTaskMetadata && !incoming.hasTaskMetadata)
    // Body-coupled sticky fields (slock#17299): preserved on sparse patches only while body text is unchanged.
    val preserveStoredResolvedQuotes =
        staleBody || (stored.hasResolvedQuotes && !incoming.hasResolvedQuotes && !bodyChanged)
    val preserveStoredExternalMentionSpans =
        staleBody || (stored.hasExternalMentionSpans && !incoming.hasExternalMentionSpans && !bodyChanged)
    val effectiveExternalMentionSpans =
        when {
            stored.externalMentionSpans == null && incoming.externalMentionSpans == null -> null
            staleBody -> stored.externalMentionSpans.orEmpty().filter { it.matchesBodySlice(effectiveContent) }
            else ->
                mergeMentionSpans(
                    incomingBody = incoming.content,
                    incomingSpans = incoming.externalMentionSpans,
                    heldBody = storedContent,
                    heldSpans = stored.externalMentionSpans,
                )
        }
    val effectiveDeletedBy =
        if (staleBodyAndMetadata) stored.deletedBy.cleanOrNull() else (incoming.deletedBy.cleanOrNull() ?: stored.deletedBy.cleanOrNull())
    val effectiveAttachmentCommentCounts =
        if (staleBodyAndMetadata) {
            stored.attachmentCommentCounts
        } else {
            mergeAttachmentCommentCounts(held = stored.attachmentCommentCounts, incoming = incoming.attachmentCommentCounts)
        }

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
        rejectedWholeCopy = staleBodyAndMetadata,
        keptHeldBodyForOlderRevision = keptHeldBodyForOlderRevision,
        deletedBy = effectiveDeletedBy,
        systemSubtype = stored.systemSubtype.cleanOrNull() ?: incoming.systemSubtype.cleanOrNull(),
        actionCardOutcome = actionCardFactsMerge.outcome,
        heldActionCardOptionalKeys = actionCardFactsMerge.heldOptionalKeys,
        olderSameStateActionCard = olderSameStateActionCard,
        externalMentionSpans = effectiveExternalMentionSpans,
        attachmentCommentCounts = effectiveAttachmentCommentCounts,
        seqConflict = seqConflict,
    )
}
