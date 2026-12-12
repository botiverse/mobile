@file:OptIn(ExperimentalJsExport::class)

package build.raft.messagesync.core.js

import build.raft.messagesync.core.ActionCardFacts as CoreActionCardFacts
import build.raft.messagesync.core.ActionCardMergeOutcome as CoreActionCardMergeOutcome
import build.raft.messagesync.core.InboxPreviewExtractInput as CoreInboxPreviewExtractInput
import build.raft.messagesync.core.MentionSpanFact as CoreMentionSpanFact
import build.raft.messagesync.core.MessageFactCompleteness as CoreMessageFactCompleteness
import build.raft.messagesync.core.MessageLatticeMergeResult as CoreMessageLatticeMergeResult
import build.raft.messagesync.core.MessageLatticeSnapshot as CoreMessageLatticeSnapshot
import build.raft.messagesync.core.MessageVersionMergeDecision as CoreMessageVersionMergeDecision
import build.raft.messagesync.core.MessageVersionSnapshot as CoreMessageVersionSnapshot
import build.raft.messagesync.core.MessageWindowDirection as CoreMessageWindowDirection
import build.raft.messagesync.core.MessageWindowProof as CoreMessageWindowProof
import build.raft.messagesync.core.MessageWindowRowSnapshot as CoreMessageWindowRowSnapshot
import build.raft.messagesync.core.PartitionScopeDescriptor as CorePartitionScopeDescriptor
import build.raft.messagesync.core.ReplyPreviewExtractInput as CoreReplyPreviewExtractInput
import build.raft.messagesync.core.ScopeCoverageSummary as CoreScopeCoverageSummary
import build.raft.messagesync.core.ScopeGapFetchPlan as CoreScopeGapFetchPlan
import build.raft.messagesync.core.ScopeGapPlanInput as CoreScopeGapPlanInput
import build.raft.messagesync.core.SyncMessageSegment as CoreSyncMessageSegment
import build.raft.messagesync.core.ThreadIdEvolutionOutcome as CoreThreadIdEvolutionOutcome
import build.raft.messagesync.core.ThreadUnifiedLoadingDecision as CoreThreadUnifiedLoadingDecision
import build.raft.messagesync.core.ThreadUnifiedLoadingSlot as CoreThreadUnifiedLoadingSlot
import build.raft.messagesync.core.ViewportGapRequest as CoreViewportGapRequest
import build.raft.messagesync.core.classifyMessageWindowDiff as coreClassifyMessageWindowDiff
import build.raft.messagesync.core.compareCanonicalBodyRevision as coreCompareCanonicalBodyRevision
import build.raft.messagesync.core.compareNonNegativeDecimalRevision as coreCompareNonNegativeDecimalRevision
import build.raft.messagesync.core.deriveScopeCoverageSummary as coreDeriveScopeCoverageSummary
import build.raft.messagesync.core.doesPreviewTextDifferFromCanonical as coreDoesPreviewTextDifferFromCanonical
import build.raft.messagesync.core.evaluateMessageWindowSegment as coreEvaluateMessageWindowSegment
import build.raft.messagesync.core.evaluateThreadIdNonBodyEvolution as coreEvaluateThreadIdNonBodyEvolution
import build.raft.messagesync.core.evaluateVersionFirstMerge as coreEvaluateVersionFirstMerge
import build.raft.messagesync.core.evaluateWholeWindowReplacement as coreEvaluateWholeWindowReplacement
import build.raft.messagesync.core.extractInboxPreviewCandidates as coreExtractInboxPreviewCandidates
import build.raft.messagesync.core.isMessageBehindServerHistoryCutoff as coreIsMessageBehindServerHistoryCutoff
import build.raft.messagesync.core.isRegressingActionCardState as coreIsRegressingActionCardState
import build.raft.messagesync.core.isTerminalActionCardState as coreIsTerminalActionCardState
import build.raft.messagesync.core.mergeMessageLattice as coreMergeMessageLattice
import build.raft.messagesync.core.mergeSyncSegments as coreMergeSyncSegments
import build.raft.messagesync.core.normalizeCanonicalBodyRevision as coreNormalizeCanonicalBodyRevision
import build.raft.messagesync.core.normalizeMessagePreviewText as coreNormalizeMessagePreviewText
import build.raft.messagesync.core.normalizeNonNegativeDecimalRevision as coreNormalizeNonNegativeDecimalRevision
import build.raft.messagesync.core.normalizeSyncSegments as coreNormalizeSyncSegments
import build.raft.messagesync.core.parseIso8601EpochMillisOrNull as coreParseIso8601EpochMillisOrNull
import build.raft.messagesync.core.planScopeGapFetch as corePlanScopeGapFetch
import build.raft.messagesync.core.reconcileVisibleScopes as coreReconcileVisibleScopes
import build.raft.messagesync.core.resolveThreadUnifiedLoadingState as coreResolveThreadUnifiedLoadingState
import build.raft.messagesync.core.shouldUseSilentFirstFrameCalibration as coreShouldUseSilentFirstFrameCalibration
import build.raft.messagesync.core.staleThreadPreviewScopeIdToDelete as coreStaleThreadPreviewScopeIdToDelete
import build.raft.messagesync.core.stripPreviewEllipsis as coreStripPreviewEllipsis

// ---------------------------------------------------------------------------
// 1. Version-First Merge Lattice & Incoming Message Lattice (1B Pilot)
// ---------------------------------------------------------------------------

private fun parseCompleteness(raw: String?): CoreMessageFactCompleteness =
    when (raw?.trim()?.lowercase()) {
        null, "", "canonical_full", "canonicalfull" -> CoreMessageFactCompleteness.CanonicalFull
        "partial_realtime", "partialrealtime" -> CoreMessageFactCompleteness.PartialRealtime
        "preview_stub", "previewstub" -> CoreMessageFactCompleteness.PreviewStub
        else -> throw IllegalArgumentException("Unknown completeness tier: '$raw'")
    }

private fun parseWindowDirection(raw: String): CoreMessageWindowDirection =
    when (raw.trim().lowercase()) {
        "latest" -> CoreMessageWindowDirection.Latest
        "before" -> CoreMessageWindowDirection.Before
        "after" -> CoreMessageWindowDirection.After
        "context" -> CoreMessageWindowDirection.Context
        "by-activity", "by_activity", "byactivity" -> CoreMessageWindowDirection.ByActivity
        else -> throw IllegalArgumentException("Unknown message window direction: '$raw'")
    }

private fun CoreMessageVersionMergeDecision.toJs(): MessageVersionMergeDecision =
    when (this) {
        CoreMessageVersionMergeDecision.KeepStored ->
            MessageVersionMergeDecision(
                kind = "keep_stored",
                needsFullHydration = false,
                deletePreview = false,
                incomingWinsBody = false,
            )

        is CoreMessageVersionMergeDecision.AcceptIncoming ->
            MessageVersionMergeDecision(
                kind = "accept_incoming",
                needsFullHydration = needsFullHydration,
                deletePreview = deletePreview,
                incomingWinsBody = true,
            )

        CoreMessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration ->
            MessageVersionMergeDecision(
                kind = "keep_stored_body_mark_needs_full_hydration",
                needsFullHydration = true,
                deletePreview = false,
                incomingWinsBody = false,
            )

        CoreMessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate ->
            MessageVersionMergeDecision(
                kind = "replace_displayed_body_with_preview_and_hydrate",
                needsFullHydration = true,
                deletePreview = false,
                incomingWinsBody = true,
            )

        is CoreMessageVersionMergeDecision.MergeSameVersion ->
            MessageVersionMergeDecision(
                kind = "merge_same_version",
                needsFullHydration = false,
                deletePreview = deletePreview,
                incomingWinsBody = incomingWinsBody,
            )
    }

/** Plain JS/TS object input for [evaluateVersionFirstMerge]. */
@JsExport
external interface MessageVersionSnapshotInput {
    val deletedAt: String?
        get() = definedExternally
    val bodyRevision: String?
        get() = definedExternally
    val editedAt: String?
        get() = definedExternally
    val updatedAt: String?
        get() = definedExternally
    val content: String?
        get() = definedExternally
    /** One of `"canonical_full"` (default), `"partial_realtime"`, or `"preview_stub"`. */
    val completeness: String?
        get() = definedExternally
    val truncated: Boolean?
        get() = definedExternally
    val versionless: Boolean?
        get() = definedExternally
}

/** Result of [evaluateVersionFirstMerge]. */
@JsExport
class MessageVersionMergeDecision(
    /**
     * One of:
     * - `"keep_stored"`
     * - `"accept_incoming"`
     * - `"keep_stored_body_mark_needs_full_hydration"`
     * - `"replace_displayed_body_with_preview_and_hydrate"`
     * - `"merge_same_version"`
     */
    val kind: String,
    val needsFullHydration: Boolean,
    val deletePreview: Boolean,
    val incomingWinsBody: Boolean,
)

/** Plain JS/TS object input for [mergeMessageLattice] (1B shadow against Web `mergeIncomingMessage`). */
@JsExport
external interface MessageLatticeSnapshotInput {
    val seq: Long?
        get() = definedExternally
    val content: String?
        get() = definedExternally
    val bodyRevision: String?
        get() = definedExternally
    val cardRevision: String?
        get() = definedExternally
    val editedAt: String?
        get() = definedExternally
    val updatedAt: String?
        get() = definedExternally
    val deletedAt: String?
        get() = definedExternally
    val createdAt: String?
        get() = definedExternally
    val authorId: String?
        get() = definedExternally
    val threadId: String?
        get() = definedExternally
    /** One of `"canonical_full"` (default), `"partial_realtime"`, or `"preview_stub"`. */
    val completeness: String?
        get() = definedExternally
    val truncated: Boolean?
        get() = definedExternally
    val versionless: Boolean?
        get() = definedExternally
    val actionCardState: String?
        get() = definedExternally
    val actionCardConfirmationVersion: Int?
        get() = definedExternally
    val isSaved: Boolean?
        get() = definedExternally
    val isThreadFollowed: Boolean?
        get() = definedExternally
    val hiddenForMe: Boolean?
        get() = definedExternally
    val replyCount: Int?
        get() = definedExternally
    val unreadReplyCount: Int?
        get() = definedExternally
    val firstUnreadReplyMessageId: String?
        get() = definedExternally
    val delegatedBy: String?
        get() = definedExternally
    val hasActionCard: Boolean?
        get() = definedExternally
    val hasReactions: Boolean?
        get() = definedExternally
    val hasAttachments: Boolean?
        get() = definedExternally
    val hasResolvedQuotes: Boolean?
        get() = definedExternally
    val hasExternalMentionSpans: Boolean?
        get() = definedExternally
    val hasForwardBundle: Boolean?
        get() = definedExternally
    val hasCommentRef: Boolean?
        get() = definedExternally
    val hasTaskMetadata: Boolean?
        get() = definedExternally
    val deletedBy: String?
        get() = definedExternally
    val systemSubtype: String?
        get() = definedExternally
    /** When set, drives the action card rule instead of `actionCardState` / `actionCardConfirmationVersion`. */
    val actionCard: ActionCardFactsInput?
        get() = definedExternally
    /** Omitted (undefined) when the copy omits its spans. */
    val externalMentionSpans: Array<MentionSpanInput>?
        get() = definedExternally
    /** Omitted (undefined) when the copy omits its attachments. */
    val attachmentCommentCounts: Array<AttachmentCommentCountInput>?
        get() = definedExternally
}

/** Plain JS/TS object input for an action card's merge facts (core `ActionCardFacts`). */
@JsExport
external interface ActionCardFactsInput {
    val state: String?
        get() = definedExternally
    val confirmationVersion: Int?
        get() = definedExternally
    val executedAt: String?
        get() = definedExternally
    val hasResult: Boolean?
        get() = definedExternally
    /** Names of the one-way optional card keys this copy carries (`expiresAt`, `closedAt`, ...). */
    val optionalKeys: Array<String>?
        get() = definedExternally
}

/** Plain JS/TS object input for an external mention span (UTF-16 offsets into the body). */
@JsExport
external interface MentionSpanInput {
    val id: String
    val label: String
    val start: Int
    val end: Int
}

/** Plain JS/TS object input for one attachment's comment count. */
@JsExport
external interface AttachmentCommentCountInput {
    val attachmentId: String
    val commentCount: Int
}

/** An external mention span in a [MessageLatticeMergeResult]. */
@JsExport
class MentionSpan(
    val id: String,
    val label: String,
    val start: Int,
    val end: Int,
)

/** One attachment's comment count in a [MessageLatticeMergeResult]. */
@JsExport
class AttachmentCommentCount(
    val attachmentId: String,
    val commentCount: Int,
)

/** D4: two copies disagree on `seq`; the held one stays. */
@JsExport
class MessageSeqConflict(
    val heldSeq: Long,
    val incomingSeq: Long,
)

/** Deterministic merge decision & field-preservation result produced by [mergeMessageLattice]. */
@JsExport
class MessageLatticeMergeResult(
    val decision: MessageVersionMergeDecision,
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
    val rejectedWholeCopy: Boolean,
    val keptHeldBodyForOlderRevision: Boolean,
    val deletedBy: String?,
    val systemSubtype: String?,
    /** One of `"no_card"`, `"keep_held"`, `"take_incoming"`, `"take_incoming_with_held_optional_keys"`. */
    val actionCardOutcome: String,
    val heldActionCardOptionalKeys: Array<String>,
    val olderSameStateActionCard: Boolean,
    val externalMentionSpans: Array<MentionSpan>?,
    val attachmentCommentCounts: Array<AttachmentCommentCount>?,
    val seqConflict: MessageSeqConflict?,
)

/** Outcome of [evaluateThreadIdNonBodyEvolution]. */
@JsExport
class ThreadIdEvolutionOutcome(
    val effectiveThreadId: String?,
    val stalePreviewThreadIdToDelete: String?,
    val needsFullHydration: Boolean,
)

private fun MessageVersionSnapshotInput.toCore(): CoreMessageVersionSnapshot {
    val cleanDeleted = deletedAt
    val cleanBodyRev = bodyRevision
    val cleanEdited = editedAt
    val cleanUpdated = updatedAt
    val effectiveVersionless =
        versionless ?: (cleanDeleted == null && cleanBodyRev == null && cleanEdited == null && cleanUpdated == null)
    return CoreMessageVersionSnapshot(
        deletedAt = cleanDeleted,
        bodyRevision = cleanBodyRev,
        editedAt = cleanEdited,
        updatedAt = cleanUpdated,
        content = content ?: "",
        completeness = parseCompleteness(completeness),
        truncated = truncated ?: false,
        versionless = effectiveVersionless,
    )
}

private fun MessageLatticeSnapshotInput.toCore(): CoreMessageLatticeSnapshot {
    val effectiveHasActionCard = hasActionCard ?: (actionCardState != null || cardRevision != null)
    return CoreMessageLatticeSnapshot(
        seq = seq,
        content = content,
        bodyRevision = bodyRevision,
        cardRevision = cardRevision,
        editedAt = editedAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        createdAt = createdAt,
        authorId = authorId,
        threadId = threadId,
        completeness = parseCompleteness(completeness),
        truncated = truncated ?: false,
        versionless = versionless,
        actionCardState = actionCardState,
        actionCardConfirmationVersion = actionCardConfirmationVersion,
        isSaved = isSaved,
        isThreadFollowed = isThreadFollowed,
        hiddenForMe = hiddenForMe,
        replyCount = replyCount,
        unreadReplyCount = unreadReplyCount,
        firstUnreadReplyMessageId = firstUnreadReplyMessageId,
        delegatedBy = delegatedBy,
        hasActionCard = effectiveHasActionCard,
        hasReactions = hasReactions ?: false,
        hasAttachments = hasAttachments ?: false,
        hasResolvedQuotes = hasResolvedQuotes ?: false,
        hasExternalMentionSpans = hasExternalMentionSpans ?: false,
        hasForwardBundle = hasForwardBundle ?: false,
        hasCommentRef = hasCommentRef ?: false,
        hasTaskMetadata = hasTaskMetadata ?: false,
        deletedBy = deletedBy,
        systemSubtype = systemSubtype,
        actionCard =
            actionCard?.let { card ->
                CoreActionCardFacts(
                    state = card.state,
                    confirmationVersion = card.confirmationVersion,
                    executedAt = card.executedAt,
                    hasResult = card.hasResult ?: false,
                    optionalKeys = card.optionalKeys?.toSet().orEmpty(),
                )
            },
        externalMentionSpans =
            externalMentionSpans?.map { span ->
                CoreMentionSpanFact(id = span.id, label = span.label, start = span.start, end = span.end)
            },
        attachmentCommentCounts = attachmentCommentCounts?.associate { it.attachmentId to it.commentCount },
    )
}

private fun CoreActionCardMergeOutcome.toJs(): String =
    when (this) {
        CoreActionCardMergeOutcome.NoCard -> "no_card"
        CoreActionCardMergeOutcome.KeepHeld -> "keep_held"
        CoreActionCardMergeOutcome.TakeIncoming -> "take_incoming"
        CoreActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys -> "take_incoming_with_held_optional_keys"
    }

private fun CoreMessageLatticeMergeResult.toJs(): MessageLatticeMergeResult =
    MessageLatticeMergeResult(
        decision = versionDecision.toJs(),
        bodyChanged = bodyChanged,
        needsFullHydration = needsFullHydration,
        deletePreview = deletePreview,
        rejectedByOlderCardRevision = rejectedByOlderCardRevision,
        blockedActionCardRegression = blockedActionCardRegression,
        acceptIncomingAuthorPresentation = acceptIncomingAuthorPresentation,
        seq = seq,
        content = content,
        bodyRevision = bodyRevision,
        cardRevision = cardRevision,
        editedAt = editedAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        createdAt = createdAt,
        authorId = authorId,
        threadId = threadId,
        stalePreviewThreadIdToDelete = stalePreviewThreadIdToDelete,
        actionCardState = actionCardState,
        actionCardConfirmationVersion = actionCardConfirmationVersion,
        isSaved = isSaved,
        isThreadFollowed = isThreadFollowed,
        hiddenForMe = hiddenForMe,
        replyCount = replyCount,
        unreadReplyCount = unreadReplyCount,
        firstUnreadReplyMessageId = firstUnreadReplyMessageId,
        delegatedBy = delegatedBy,
        preserveStoredActionCard = preserveStoredActionCard,
        preserveStoredReactions = preserveStoredReactions,
        preserveStoredAttachments = preserveStoredAttachments,
        preserveStoredResolvedQuotes = preserveStoredResolvedQuotes,
        preserveStoredExternalMentionSpans = preserveStoredExternalMentionSpans,
        preserveStoredForwardBundle = preserveStoredForwardBundle,
        preserveStoredCommentRef = preserveStoredCommentRef,
        preserveStoredTaskMetadata = preserveStoredTaskMetadata,
        rejectedWholeCopy = rejectedWholeCopy,
        keptHeldBodyForOlderRevision = keptHeldBodyForOlderRevision,
        deletedBy = deletedBy,
        systemSubtype = systemSubtype,
        actionCardOutcome = actionCardOutcome.toJs(),
        heldActionCardOptionalKeys = heldActionCardOptionalKeys.toTypedArray(),
        olderSameStateActionCard = olderSameStateActionCard,
        externalMentionSpans =
            externalMentionSpans?.map { MentionSpan(id = it.id, label = it.label, start = it.start, end = it.end) }?.toTypedArray(),
        attachmentCommentCounts =
            attachmentCommentCounts?.map { (id, count) -> AttachmentCommentCount(attachmentId = id, commentCount = count) }?.toTypedArray(),
        seqConflict = seqConflict?.let { MessageSeqConflict(heldSeq = it.heldSeq, incomingSeq = it.incomingSeq) },
    )

/**
 * Primary 1B pilot entry point: 1:1 shadow counterpart for Web `mergeIncomingMessage(existing, incoming)`.
 */
@JsExport
fun mergeMessageLattice(
    stored: MessageLatticeSnapshotInput?,
    incoming: MessageLatticeSnapshotInput,
): MessageLatticeMergeResult =
    coreMergeMessageLattice(
        stored = stored?.toCore(),
        incoming = incoming.toCore(),
    ).toJs()

/** Pure Version-First Merge Lattice (RFC v9 §2.2). */
@JsExport
fun evaluateVersionFirstMerge(
    stored: MessageVersionSnapshotInput?,
    incoming: MessageVersionSnapshotInput,
): MessageVersionMergeDecision =
    coreEvaluateVersionFirstMerge(
        stored = stored?.toCore(),
        incoming = incoming.toCore(),
    ).toJs()

/** Evaluates non-body `threadId` evolution without triggering body hydration (RFC v9 §7). */
@JsExport
fun evaluateThreadIdNonBodyEvolution(
    storedThreadId: String?,
    incomingThreadId: String?,
): ThreadIdEvolutionOutcome {
    val result: CoreThreadIdEvolutionOutcome =
        coreEvaluateThreadIdNonBodyEvolution(storedThreadId = storedThreadId, incomingThreadId = incomingThreadId)
    return ThreadIdEvolutionOutcome(
        effectiveThreadId = result.effectiveThreadId,
        stalePreviewThreadIdToDelete = result.stalePreviewThreadIdToDelete,
        needsFullHydration = result.needsFullHydration,
    )
}

@JsExport
fun isTerminalActionCardState(state: String?): Boolean = coreIsTerminalActionCardState(state)

@JsExport
fun isRegressingActionCardState(
    storedState: String?,
    incomingState: String?,
    storedConfirmationVersion: Int? = null,
    incomingConfirmationVersion: Int? = null,
): Boolean =
    coreIsRegressingActionCardState(
        storedState = storedState,
        incomingState = incomingState,
        storedConfirmationVersion = storedConfirmationVersion,
        incomingConfirmationVersion = incomingConfirmationVersion,
    )

@JsExport
fun normalizeCanonicalBodyRevision(raw: String?): String? = coreNormalizeCanonicalBodyRevision(raw)

@JsExport
fun compareCanonicalBodyRevision(a: String, b: String): Int = coreCompareCanonicalBodyRevision(a, b)

@JsExport
fun normalizeNonNegativeDecimalRevision(raw: String?): String? = coreNormalizeNonNegativeDecimalRevision(raw)

@JsExport
fun compareNonNegativeDecimalRevision(a: String, b: String): Int = coreCompareNonNegativeDecimalRevision(a, b)

@JsExport
fun parseIso8601EpochMillisOrNull(raw: String?): Long? = coreParseIso8601EpochMillisOrNull(raw)

@JsExport
fun normalizeMessagePreviewText(text: String): String = coreNormalizeMessagePreviewText(text)

@JsExport
fun stripPreviewEllipsis(normalizedPreview: String): String = coreStripPreviewEllipsis(normalizedPreview)

@JsExport
fun doesPreviewTextDifferFromCanonical(
    storedContent: String,
    previewContent: String,
    truncated: Boolean,
): Boolean = coreDoesPreviewTextDifferFromCanonical(storedContent, previewContent, truncated)

// ---------------------------------------------------------------------------
// 2. Segment / Gap Model, Coverage Summary & Gap Planner
// ---------------------------------------------------------------------------

/** Plain JS/TS object input representing a proven contiguous `[lowSeq, highSeq]` segment. */
@JsExport
external interface SyncMessageSegmentInput {
    val lowSeq: Long
    val highSeq: Long
    val reachesOldest: Boolean
    val headAtVerify: Boolean
}

/** Proven contiguous `[lowSeq, highSeq]` segment (native JS `bigint` sequence numbers). */
@JsExport
class SyncMessageSegment(
    val lowSeq: Long,
    val highSeq: Long,
    val reachesOldest: Boolean,
    val headAtVerify: Boolean,
)

/** Plain JS/TS object input describing a server `messageWindow` proof. */
@JsExport
external interface MessageWindowProofInput {
    /** One of `"latest"`, `"before"`, `"after"`, `"context"`, or `"by-activity"`. */
    val direction: String
    val coveredAfterSeq: Long?
        get() = definedExternally
    val coveredThroughSeq: Long?
        get() = definedExternally
    val completeThroughLatest: Boolean
    val historyLimited: Boolean
    val serverHistoryCutoffIso: String?
        get() = definedExternally
}

/** Input for [shouldUseSilentFirstFrameCalibration]. */
@JsExport
external interface SilentFirstFrameCalibrationInput {
    val unifiedMessageStoreEnabled: Boolean
    val durableLastKnown: Boolean
    val durableReachedOldest: Boolean
    val mainLoadFailed: Boolean
    val localReplyCount: Int
    val knownReplyCount: Int?
        get() = definedExternally
    val hasTruncatedLocalReply: Boolean
    val originReady: Boolean
    val focusedAtLatestReply: Boolean?
        get() = definedExternally
}

/** Input for [deriveScopeCoverageSummary]. */
@JsExport
external interface ScopeCoverageSummaryInput {
    val segments: Array<SyncMessageSegmentInput>
    val localCanonicalCount: Int
    val localPreviewCount: Int
    val knownReplyCount: Int?
        get() = definedExternally
    val historyLimited: Boolean
}

/** Aggregated local coverage summary returned by [deriveScopeCoverageSummary]. */
@JsExport
class ScopeCoverageSummary(
    val reachesOldest: Boolean,
    val headAtVerify: Boolean,
    val highestCoveredSeq: Long?,
    val lowestCoveredSeq: Long?,
    val hasOlderGap: Boolean,
    val hasNewerGap: Boolean,
    val segmentCount: Int,
    val hasLocalCoverage: Boolean,
)

/** Viewport gap request input for [planScopeGapFetch]. */
@JsExport
external interface ViewportGapRequestInput {
    /** One of `"latest"`, `"older"`, `"newer"`, or `"anchor"`. */
    val kind: String
    val oldestLoadedSeq: Long?
        get() = definedExternally
    val newestLoadedSeq: Long?
        get() = definedExternally
    val anchorMessageId: String?
        get() = definedExternally
    val anchorSeq: Long?
        get() = definedExternally
}

/** Input for [planScopeGapFetch]. */
@JsExport
external interface ScopeGapPlanInput {
    val segments: Array<SyncMessageSegmentInput>
    val request: ViewportGapRequestInput
    val localCanonicalCount: Int?
        get() = definedExternally
    val localPreviewCount: Int?
        get() = definedExternally
    val knownReplyCount: Int?
        get() = definedExternally
    val historyLimited: Boolean?
        get() = definedExternally
    val hasPendingNewerHint: Boolean?
        get() = definedExternally
}

/** Gap-driven fetch plan returned by [planScopeGapFetch]. */
@JsExport
class ScopeGapFetchPlan(
    /**
     * One of `"covered_locally"`, `"fetch_latest"`, `"fetch_before"`, `"fetch_after"`, or
     * `"fetch_context"`.
     */
    val kind: String,
    val silentCalibration: Boolean,
    val beforeSeq: Long?,
    val afterSeq: Long?,
    val targetStopSeq: Long?,
    val anchorMessageId: String?,
)

private fun SyncMessageSegmentInput.toCore(): CoreSyncMessageSegment =
    CoreSyncMessageSegment(
        lowSeq = lowSeq,
        highSeq = highSeq,
        reachesOldest = reachesOldest,
        headAtVerify = headAtVerify,
    )

private fun CoreSyncMessageSegment.toJs(): SyncMessageSegment =
    SyncMessageSegment(
        lowSeq = lowSeq,
        highSeq = highSeq,
        reachesOldest = reachesOldest,
        headAtVerify = headAtVerify,
    )

private fun MessageWindowProofInput.toCore(): CoreMessageWindowProof =
    CoreMessageWindowProof(
        direction = parseWindowDirection(direction),
        coveredAfterSeq = coveredAfterSeq,
        coveredThroughSeq = coveredThroughSeq,
        completeThroughLatest = completeThroughLatest,
        historyLimited = historyLimited,
        serverHistoryCutoffIso = serverHistoryCutoffIso,
    )

private fun ViewportGapRequestInput.toCore(): CoreViewportGapRequest =
    when (kind.trim().lowercase()) {
        "latest" -> CoreViewportGapRequest.Latest
        "older" -> CoreViewportGapRequest.Older(
            oldestLoadedSeq = requireNotNull(oldestLoadedSeq) { "ViewportGapRequest 'older' requires oldestLoadedSeq" },
        )
        "newer" -> CoreViewportGapRequest.Newer(
            newestLoadedSeq = requireNotNull(newestLoadedSeq) { "ViewportGapRequest 'newer' requires newestLoadedSeq" },
        )
        "anchor" -> CoreViewportGapRequest.Anchor(
            anchorMessageId = requireNotNull(anchorMessageId) { "ViewportGapRequest 'anchor' requires anchorMessageId" },
            anchorSeq = anchorSeq,
        )
        else -> throw IllegalArgumentException("Unknown ViewportGapRequest kind: '$kind'")
    }

@JsExport
fun evaluateMessageWindowSegment(proof: MessageWindowProofInput): SyncMessageSegment? =
    coreEvaluateMessageWindowSegment(proof.toCore())?.toJs()

@JsExport
fun isMessageBehindServerHistoryCutoff(
    messageCreatedAtIso: String?,
    historyLimited: Boolean,
    serverHistoryCutoffIso: String?,
): Boolean =
    coreIsMessageBehindServerHistoryCutoff(
        messageCreatedAtIso = messageCreatedAtIso,
        historyLimited = historyLimited,
        serverHistoryCutoffIso = serverHistoryCutoffIso,
    )

@JsExport
fun shouldUseSilentFirstFrameCalibration(input: SilentFirstFrameCalibrationInput): Boolean =
    coreShouldUseSilentFirstFrameCalibration(
        unifiedMessageStoreEnabled = input.unifiedMessageStoreEnabled,
        durableLastKnown = input.durableLastKnown,
        durableReachedOldest = input.durableReachedOldest,
        mainLoadFailed = input.mainLoadFailed,
        localReplyCount = input.localReplyCount,
        knownReplyCount = input.knownReplyCount,
        hasTruncatedLocalReply = input.hasTruncatedLocalReply,
        originReady = input.originReady,
        focusedAtLatestReply = input.focusedAtLatestReply ?: false,
    )

@JsExport
fun normalizeSyncSegments(segments: Array<SyncMessageSegmentInput>): Array<SyncMessageSegment> =
    coreNormalizeSyncSegments(segments.map { it.toCore() }).map { it.toJs() }.toTypedArray()

@JsExport
fun mergeSyncSegments(
    existing: Array<SyncMessageSegmentInput>,
    incoming: SyncMessageSegmentInput,
): Array<SyncMessageSegment> =
    coreMergeSyncSegments(
        existing = existing.map { it.toCore() },
        incoming = incoming.toCore(),
    ).map { it.toJs() }.toTypedArray()

@JsExport
fun deriveScopeCoverageSummary(input: ScopeCoverageSummaryInput): ScopeCoverageSummary {
    val summary: CoreScopeCoverageSummary =
        coreDeriveScopeCoverageSummary(
            segments = input.segments.map { it.toCore() },
            localCanonicalCount = input.localCanonicalCount,
            localPreviewCount = input.localPreviewCount,
            knownReplyCount = input.knownReplyCount,
            historyLimited = input.historyLimited,
        )
    return ScopeCoverageSummary(
        reachesOldest = summary.reachesOldest,
        headAtVerify = summary.headAtVerify,
        highestCoveredSeq = summary.highestCoveredSeq,
        lowestCoveredSeq = summary.lowestCoveredSeq,
        hasOlderGap = summary.hasOlderGap,
        hasNewerGap = summary.hasNewerGap,
        segmentCount = summary.segmentCount,
        hasLocalCoverage = summary.hasLocalCoverage,
    )
}

@JsExport
fun planScopeGapFetch(input: ScopeGapPlanInput): ScopeGapFetchPlan {
    val plan: CoreScopeGapFetchPlan =
        corePlanScopeGapFetch(
            CoreScopeGapPlanInput(
                segments = input.segments.map { it.toCore() },
                request = input.request.toCore(),
                localCanonicalCount = input.localCanonicalCount ?: 0,
                localPreviewCount = input.localPreviewCount ?: 0,
                knownReplyCount = input.knownReplyCount,
                historyLimited = input.historyLimited ?: false,
                hasPendingNewerHint = input.hasPendingNewerHint ?: false,
            ),
        )
    return when (plan) {
        CoreScopeGapFetchPlan.CoveredLocally ->
            ScopeGapFetchPlan(
                kind = "covered_locally",
                silentCalibration = false,
                beforeSeq = null,
                afterSeq = null,
                targetStopSeq = null,
                anchorMessageId = null,
            )

        is CoreScopeGapFetchPlan.FetchLatest ->
            ScopeGapFetchPlan(
                kind = "fetch_latest",
                silentCalibration = plan.silentCalibration,
                beforeSeq = null,
                afterSeq = null,
                targetStopSeq = null,
                anchorMessageId = null,
            )

        is CoreScopeGapFetchPlan.FetchBefore ->
            ScopeGapFetchPlan(
                kind = "fetch_before",
                silentCalibration = false,
                beforeSeq = plan.beforeSeq,
                afterSeq = null,
                targetStopSeq = plan.targetStopSeq,
                anchorMessageId = null,
            )

        is CoreScopeGapFetchPlan.FetchAfter ->
            ScopeGapFetchPlan(
                kind = "fetch_after",
                silentCalibration = false,
                beforeSeq = null,
                afterSeq = plan.afterSeq,
                targetStopSeq = plan.targetStopSeq,
                anchorMessageId = null,
            )

        is CoreScopeGapFetchPlan.FetchContext ->
            ScopeGapFetchPlan(
                kind = "fetch_context",
                silentCalibration = false,
                beforeSeq = null,
                afterSeq = null,
                targetStopSeq = null,
                anchorMessageId = plan.anchorMessageId,
            )
    }
}

// ---------------------------------------------------------------------------
// 3. Whole-Window Replacement Diff
// ---------------------------------------------------------------------------

/** Plain JS/TS row input for whole-window replacement diffing. */
@JsExport
external interface MessageWindowRowSnapshotInput {
    val id: String
    val seq: Long
    val content: String
    val bodyRevision: String?
        get() = definedExternally
    val editedAt: String?
        get() = definedExternally
    val deletedAt: String?
        get() = definedExternally
}

/** Canonical row returned in [MessageWindowReplacementResult.resultingWindow]. */
@JsExport
class MessageWindowRowSnapshot(
    val id: String,
    val seq: Long,
    val content: String,
    val bodyRevision: String?,
    val editedAt: String?,
    val deletedAt: String?,
)

/** Result of [evaluateWholeWindowReplacement]. */
@JsExport
class MessageWindowReplacementResult(
    /** One of `"unchanged"`, `"appended"`, or `"changed"`. */
    val diffKind: String,
    val resultingWindow: Array<MessageWindowRowSnapshot>,
    val appendedMessageIds: Array<String>,
    val evictedMessageIds: Array<String>,
    val segment: SyncMessageSegment?,
)

private fun MessageWindowRowSnapshotInput.toCore(): CoreMessageWindowRowSnapshot =
    CoreMessageWindowRowSnapshot(
        id = id,
        seq = seq,
        content = content,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        deletedAt = deletedAt,
    )

private fun CoreMessageWindowRowSnapshot.toJs(): MessageWindowRowSnapshot =
    MessageWindowRowSnapshot(
        id = id,
        seq = seq,
        content = content,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        deletedAt = deletedAt,
    )

@JsExport
fun classifyMessageWindowDiff(
    previous: Array<MessageWindowRowSnapshotInput>,
    fresh: Array<MessageWindowRowSnapshotInput>,
): String =
    coreClassifyMessageWindowDiff(
        previous = previous.map { it.toCore() },
        fresh = fresh.map { it.toCore() },
    ).wire

@JsExport
fun evaluateWholeWindowReplacement(
    previous: Array<MessageWindowRowSnapshotInput>,
    fresh: Array<MessageWindowRowSnapshotInput>,
    proof: MessageWindowProofInput,
): MessageWindowReplacementResult {
    val result =
        coreEvaluateWholeWindowReplacement(
            previous = previous.map { it.toCore() },
            fresh = fresh.map { it.toCore() },
            proof = proof.toCore(),
        )
    return MessageWindowReplacementResult(
        diffKind = result.diffKind.wire,
        resultingWindow = result.resultingWindow.map { it.toJs() }.toTypedArray(),
        appendedMessageIds = result.appendedMessageIds.toTypedArray(),
        evictedMessageIds = result.evictedMessageIds.toTypedArray(),
        segment = result.segment?.toJs(),
    )
}

// ---------------------------------------------------------------------------
// 4. Unified Single Loading State Arbiter
// ---------------------------------------------------------------------------

/** Input for [resolveThreadUnifiedLoadingState]. */
@JsExport
external interface ThreadUnifiedLoadingInput {
    val unifiedMessageStoreEnabled: Boolean
    val silentFirstFrameCalibration: Boolean
    val originLoading: Boolean
    val replySkeletonLoading: Boolean
    val olderLoading: Boolean
    val newerLoading: Boolean
    /** Optional wire slot name: `"origin"`, `"reply_skeleton"`, `"older"`, or `"newer"`. */
    val previousActiveSlot: String?
        get() = definedExternally
}

/** Result of [resolveThreadUnifiedLoadingState]. */
@JsExport
class ThreadUnifiedLoadingDecision(
    /** Wire slot name (`"origin"`, `"reply_skeleton"`, `"older"`, `"newer"`) or `null`. */
    val activeSlot: String?,
    val showOriginLoadingPlaceholder: Boolean,
    val showReplyLoadingSkeleton: Boolean,
    val showOlderLoadingIndicator: Boolean,
    val showNewerLoadingIndicator: Boolean,
    val visibleLoadingPlaceholderCount: Int,
)

@JsExport
fun resolveThreadUnifiedLoadingState(input: ThreadUnifiedLoadingInput): ThreadUnifiedLoadingDecision {
    val decision: CoreThreadUnifiedLoadingDecision =
        coreResolveThreadUnifiedLoadingState(
            unifiedMessageStoreEnabled = input.unifiedMessageStoreEnabled,
            silentFirstFrameCalibration = input.silentFirstFrameCalibration,
            originLoading = input.originLoading,
            replySkeletonLoading = input.replySkeletonLoading,
            olderLoading = input.olderLoading,
            newerLoading = input.newerLoading,
            previousActiveSlot = CoreThreadUnifiedLoadingSlot.fromWire(input.previousActiveSlot),
        )
    return ThreadUnifiedLoadingDecision(
        activeSlot = decision.activeSlot?.wire,
        showOriginLoadingPlaceholder = decision.showOriginLoadingPlaceholder,
        showReplyLoadingSkeleton = decision.showReplyLoadingSkeleton,
        showOlderLoadingIndicator = decision.showOlderLoadingIndicator,
        showNewerLoadingIndicator = decision.showNewerLoadingIndicator,
        visibleLoadingPlaceholderCount = decision.visibleLoadingPlaceholderCount,
    )
}

// ---------------------------------------------------------------------------
// 5. Partition Cascade Scope Eviction & Stale Thread Preview Cleanup
// ---------------------------------------------------------------------------

/** Plain JS/TS scope descriptor input for [reconcileVisibleScopes]. */
@JsExport
external interface PartitionScopeDescriptorInput {
    val serverId: String
    val scopeKind: String
    val scopeId: String
    val parentScopeId: String?
        get() = definedExternally
}

/** Evicted scope descriptor returned by [reconcileVisibleScopes]. */
@JsExport
class PartitionScopeDescriptor(
    val serverId: String,
    val scopeKind: String,
    val scopeId: String,
    val parentScopeId: String?,
)

@JsExport
fun reconcileVisibleScopes(
    serverId: String,
    storedScopes: Array<PartitionScopeDescriptorInput>,
    authoritativeVisibleScopeIds: Array<String>,
): Array<PartitionScopeDescriptor> =
    coreReconcileVisibleScopes(
        serverId = serverId,
        storedScopes = storedScopes.map {
            CorePartitionScopeDescriptor(
                serverId = it.serverId,
                scopeKind = it.scopeKind,
                scopeId = it.scopeId,
                parentScopeId = it.parentScopeId,
            )
        },
        authoritativeVisibleScopeIds = authoritativeVisibleScopeIds.toSet(),
    ).map {
        PartitionScopeDescriptor(
            serverId = it.serverId,
            scopeKind = it.scopeKind,
            scopeId = it.scopeId,
            parentScopeId = it.parentScopeId,
        )
    }.toTypedArray()

@JsExport
fun staleThreadPreviewScopeIdToDelete(
    previousThreadScopeId: String?,
    resolvedLocalThreadScopeId: String?,
): String? = coreStaleThreadPreviewScopeIdToDelete(previousThreadScopeId, resolvedLocalThreadScopeId)

// ---------------------------------------------------------------------------
// 6. Inbox Preview Extraction (slock#18192 message-ID-to-revision binding)
// ---------------------------------------------------------------------------

/** Plain JS/TS reply preview entry input. */
@JsExport
external interface ReplyPreviewExtractInput {
    val messageId: String
    val content: String
    val senderId: String?
        get() = definedExternally
    val senderName: String?
        get() = definedExternally
    val senderType: String?
        get() = definedExternally
    val createdAt: String?
        get() = definedExternally
    val updatedAt: String?
        get() = definedExternally
    val bodyRevision: String?
        get() = definedExternally
    val truncated: Boolean?
        get() = definedExternally
    val attachmentCount: Int?
        get() = definedExternally
}

/** Plain JS/TS Activity/Inbox row input for [extractInboxPreviewCandidates]. */
@JsExport
external interface InboxPreviewExtractInput {
    val isThreadRow: Boolean
    val isChannelOrDmRow: Boolean
    val isTaskConversation: Boolean?
        get() = definedExternally
    val channelId: String?
        get() = definedExternally
    val channelScopeKind: String?
        get() = definedExternally
    val threadChannelId: String?
        get() = definedExternally
    val parentChannelId: String?
        get() = definedExternally
    val parentScopeKind: String?
        get() = definedExternally
    val parentMessageId: String?
        get() = definedExternally
    val parentMessagePreview: String?
        get() = definedExternally
    val parentMessageBodyRevision: String?
        get() = definedExternally
    val parentMessageSenderId: String?
        get() = definedExternally
    val parentMessageSenderType: String?
        get() = definedExternally
    val parentMessageCreatedAt: String?
        get() = definedExternally
    val parentRetracted: Boolean?
        get() = definedExternally
    val hiddenForMe: Boolean?
        get() = definedExternally
    val lastMessageId: String?
        get() = definedExternally
    val lastMessagePreview: String?
        get() = definedExternally
    val lastMessageBodyRevision: String?
        get() = definedExternally
    val lastMessageSenderId: String?
        get() = definedExternally
    val lastMessageSenderName: String?
        get() = definedExternally
    val lastMessageSenderType: String?
        get() = definedExternally
    val lastMessageAt: String?
        get() = definedExternally
    val latestActivityMessageId: String?
        get() = definedExternally
    val latestActivityPreview: String?
        get() = definedExternally
    val latestActivityBodyRevision: String?
        get() = definedExternally
    val latestActivitySenderId: String?
        get() = definedExternally
    val latestActivitySenderName: String?
        get() = definedExternally
    val latestActivitySenderType: String?
        get() = definedExternally
    val latestActivityAt: String?
        get() = definedExternally
    val latestRetracted: Boolean?
        get() = definedExternally
    val latestHiddenForMe: Boolean?
        get() = definedExternally
    val latestReplies: Array<ReplyPreviewExtractInput>?
        get() = definedExternally
}

/** Extracted preview record produced by [extractInboxPreviewCandidates]. */
@JsExport
class MessageSyncPreviewRecord(
    val id: String,
    val content: String,
    val senderId: String?,
    val senderName: String?,
    val senderType: String?,
    val createdAt: String?,
    val updatedAt: String?,
    val bodyRevision: String?,
    val truncated: Boolean,
    val attachmentCount: Int,
    val needsFullHydration: Boolean,
    /** Wire source tag: `"activity_reply"`, `"activity_parent"`, or `"channel_reply_summary"`. */
    val source: String,
    val writtenAtMs: Long,
)

/** Scoped preview write candidate produced by [extractInboxPreviewCandidates]. */
@JsExport
class ScopedPreviewWriteCandidate(
    val scopeKind: String,
    val scopeId: String,
    val preview: MessageSyncPreviewRecord,
)

@JsExport
fun extractInboxPreviewCandidates(
    input: InboxPreviewExtractInput,
    writtenAtMs: Long,
): Array<ScopedPreviewWriteCandidate> {
    val coreInput =
        CoreInboxPreviewExtractInput(
            isThreadRow = input.isThreadRow,
            isChannelOrDmRow = input.isChannelOrDmRow,
            isTaskConversation = input.isTaskConversation ?: false,
            channelId = input.channelId,
            channelScopeKind = input.channelScopeKind,
            threadChannelId = input.threadChannelId,
            parentChannelId = input.parentChannelId,
            parentScopeKind = input.parentScopeKind,
            parentMessageId = input.parentMessageId,
            parentMessagePreview = input.parentMessagePreview,
            parentMessageBodyRevision = input.parentMessageBodyRevision,
            parentMessageSenderId = input.parentMessageSenderId,
            parentMessageSenderType = input.parentMessageSenderType,
            parentMessageCreatedAt = input.parentMessageCreatedAt,
            parentRetracted = input.parentRetracted ?: false,
            hiddenForMe = input.hiddenForMe ?: false,
            lastMessageId = input.lastMessageId,
            lastMessagePreview = input.lastMessagePreview,
            lastMessageBodyRevision = input.lastMessageBodyRevision,
            lastMessageSenderId = input.lastMessageSenderId,
            lastMessageSenderName = input.lastMessageSenderName,
            lastMessageSenderType = input.lastMessageSenderType,
            lastMessageAt = input.lastMessageAt,
            latestActivityMessageId = input.latestActivityMessageId,
            latestActivityPreview = input.latestActivityPreview,
            latestActivityBodyRevision = input.latestActivityBodyRevision,
            latestActivitySenderId = input.latestActivitySenderId,
            latestActivitySenderName = input.latestActivitySenderName,
            latestActivitySenderType = input.latestActivitySenderType,
            latestActivityAt = input.latestActivityAt,
            latestRetracted = input.latestRetracted ?: false,
            latestHiddenForMe = input.latestHiddenForMe ?: false,
            latestReplies = input.latestReplies?.map { reply ->
                CoreReplyPreviewExtractInput(
                    messageId = reply.messageId,
                    content = reply.content,
                    senderId = reply.senderId,
                    senderName = reply.senderName,
                    senderType = reply.senderType,
                    createdAt = reply.createdAt,
                    updatedAt = reply.updatedAt,
                    bodyRevision = reply.bodyRevision,
                    truncated = reply.truncated ?: false,
                    attachmentCount = reply.attachmentCount ?: 0,
                )
            } ?: emptyList(),
        )
    return coreExtractInboxPreviewCandidates(coreInput, writtenAtMs).map { candidate ->
        ScopedPreviewWriteCandidate(
            scopeKind = candidate.scopeKind,
            scopeId = candidate.scopeId,
            preview = MessageSyncPreviewRecord(
                id = candidate.preview.id,
                content = candidate.preview.content,
                senderId = candidate.preview.senderId,
                senderName = candidate.preview.senderName,
                senderType = candidate.preview.senderType,
                createdAt = candidate.preview.createdAt,
                updatedAt = candidate.preview.updatedAt,
                bodyRevision = candidate.preview.bodyRevision,
                truncated = candidate.preview.truncated,
                attachmentCount = candidate.preview.attachmentCount,
                needsFullHydration = candidate.preview.needsFullHydration,
                source = candidate.preview.source.wire,
                writtenAtMs = candidate.preview.writtenAtMs,
            ),
        )
    }.toTypedArray()
}
