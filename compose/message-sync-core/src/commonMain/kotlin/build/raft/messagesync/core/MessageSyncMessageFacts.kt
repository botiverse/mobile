package build.raft.messagesync.core

/*
 * Per-message facts that `mergeMessageLattice` gained for the thread screen merge (#378 step 0).
 * Until now each of these rules lived only in the thread screen's helpers or in the canonical store:
 * - the whole action card rule: a terminal card never reopens unless `confirmationVersion` is strictly
 *   higher (D1), the same terminal state without the server's `executedAt` or result is an older copy
 *   (#6746), and the store's one-way optional card keys;
 * - Slack-bridge external mention spans kept only while they still match their slice of the body
 *   (slock #17299);
 * - attachment comment counts: an incoming `0` never clears a known count.
 *
 * Pure kotlin-stdlib, shared by Android, iOS and the JS facade.
 */

/**
 * The facts of an action card that its merge compares. [optionalKeys] names the one-way optional keys
 * this copy carries (for example `expiresAt`, `closedAt`, `presentation`): a later copy that omits one
 * keeps the held value (the canonical store's rule).
 */
data class ActionCardFacts(
    val state: String? = null,
    val confirmationVersion: Int? = null,
    val executedAt: String? = null,
    val hasResult: Boolean = false,
    val optionalKeys: Set<String> = emptySet(),
)

/** What the caller does with the action card after [mergeActionCardFacts]. */
enum class ActionCardMergeOutcome {
    /** Neither copy has a card. */
    NoCard,

    /** The held card stays: the incoming copy omits it, is older, or would reopen an ended card. */
    KeepHeld,

    /** The incoming card replaces the held one. */
    TakeIncoming,

    /**
     * The incoming card replaces the held one, but the held values of
     * [ActionCardFactsMerge.heldOptionalKeys] (which the incoming copy omits) are kept.
     */
    TakeIncomingWithHeldOptionalKeys,
}

/** Result of [mergeActionCardFacts]. */
data class ActionCardFactsMerge(
    val outcome: ActionCardMergeOutcome,
    /** Held optional keys the caller copies onto the incoming card; empty unless [outcome] asks for it. */
    val heldOptionalKeys: Set<String> = emptySet(),
    /** The incoming copy would take an ended card back to an open state (D1). */
    val blockedRegression: Boolean = false,
    /** The incoming copy has the held terminal state but lacks its `executedAt` or result (#6746). */
    val olderSameStateCopy: Boolean = false,
)

/**
 * True when [incoming] is an older copy of the card [held] carries (Hands 2d3ecca4 / #6746), measured
 * against a held card that has ended:
 * - any non-terminal state is a regression unless its `confirmationVersion` is strictly higher (D1);
 * - the same terminal state without the server's `executedAt` while the held `executed` card has it;
 * - the same terminal state without the result while the held card has one.
 * A copy in another terminal state (executed vs expired) is the server's word and is not older.
 */
fun isOlderActionCardFacts(held: ActionCardFacts, incoming: ActionCardFacts): Boolean =
    isRegressingActionCardState(
        storedState = held.state,
        incomingState = incoming.state,
        storedConfirmationVersion = held.confirmationVersion,
        incomingConfirmationVersion = incoming.confirmationVersion,
    ) || isOlderSameTerminalStateCopy(held, incoming)

private fun isOlderSameTerminalStateCopy(held: ActionCardFacts, incoming: ActionCardFacts): Boolean {
    val heldState = held.state?.trim()?.lowercase() ?: return false
    if (!isTerminalActionCardState(heldState)) return false
    if (heldState != incoming.state?.trim()?.lowercase()) return false
    if (heldState == "executed" && !held.executedAt.isNullOrBlank() && incoming.executedAt.isNullOrBlank()) return true
    return held.hasResult && !incoming.hasResult
}

/**
 * The one action card rule (thread screen, canonical store and web shadow): which card a merge of
 * [held] and [incoming] keeps. A null side has no card (or omits it, on a sparse patch).
 */
fun mergeActionCardFacts(held: ActionCardFacts?, incoming: ActionCardFacts?): ActionCardFactsMerge {
    if (incoming == null) {
        return ActionCardFactsMerge(if (held == null) ActionCardMergeOutcome.NoCard else ActionCardMergeOutcome.KeepHeld)
    }
    if (held == null) return ActionCardFactsMerge(ActionCardMergeOutcome.TakeIncoming)
    val regression =
        isRegressingActionCardState(
            storedState = held.state,
            incomingState = incoming.state,
            storedConfirmationVersion = held.confirmationVersion,
            incomingConfirmationVersion = incoming.confirmationVersion,
        )
    if (regression) return ActionCardFactsMerge(ActionCardMergeOutcome.KeepHeld, blockedRegression = true)
    if (isOlderSameTerminalStateCopy(held, incoming)) {
        return ActionCardFactsMerge(ActionCardMergeOutcome.KeepHeld, olderSameStateCopy = true)
    }
    // A reconfirmed (reopened) card starts over: the ended card's optional keys (closedAt, handledBy,
    // the result's presentation, ...) belong to the card that ended and are not carried onto it.
    val reopens = isTerminalActionCardState(held.state) && !isTerminalActionCardState(incoming.state)
    val missing = if (reopens) emptySet() else held.optionalKeys - incoming.optionalKeys
    return if (missing.isEmpty()) {
        ActionCardFactsMerge(ActionCardMergeOutcome.TakeIncoming)
    } else {
        ActionCardFactsMerge(ActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys, heldOptionalKeys = missing)
    }
}

/**
 * A Slack-bridge external mention span (slock #17299): [label] is the exact text of the body at
 * UTF-16 code units `[start, end)`.
 */
data class MentionSpanFact(
    val id: String,
    val label: String,
    val start: Int,
    val end: Int,
)

/** Whether [this] span still names its exact slice of [body] (UTF-16 offsets). */
fun MentionSpanFact.matchesBodySlice(body: String): Boolean =
    id.isNotEmpty() &&
        label.isNotEmpty() &&
        start >= 0 &&
        end > start &&
        end <= body.length &&
        body.substring(start, end) == label

/**
 * External mention spans after a merge (slock #17299 / #17989 / #17991):
 * - an incoming copy that carries spans wins (a newer read or an edit);
 * - an incoming copy with another body (an edit that rewrote or removed the mention) drops the held spans;
 * - an incoming copy that omits spans and keeps the same body ([incomingBody] null or blank on a sparse
 *   patch) keeps the held spans whose exact slice still matches the body.
 */
fun mergeMentionSpans(
    incomingBody: String?,
    incomingSpans: List<MentionSpanFact>?,
    heldBody: String,
    heldSpans: List<MentionSpanFact>?,
): List<MentionSpanFact> {
    if (!incomingSpans.isNullOrEmpty()) return incomingSpans
    if (heldSpans.isNullOrEmpty()) return emptyList()
    if (!incomingBody.isNullOrBlank() && incomingBody != heldBody) return emptyList()
    val body = if (incomingBody.isNullOrBlank()) heldBody else incomingBody
    return heldSpans.filter { it.matchesBodySlice(body) }
}

/**
 * Attachment comment counts by attachment id after a merge: the incoming copy's attachments, where an
 * incoming `0` keeps a known count above zero (a copy read without the counts never clears them). An
 * incoming copy that omits its attachments ([incoming] null) keeps the held counts.
 */
fun mergeAttachmentCommentCounts(held: Map<String, Int>?, incoming: Map<String, Int>?): Map<String, Int>? {
    if (incoming == null) return held
    if (held.isNullOrEmpty()) return incoming
    var changed = false
    val merged =
        incoming.mapValues { (id, count) ->
            val known = held[id]
            if (count == 0 && known != null && known > 0) {
                changed = true
                known
            } else {
                count
            }
        }
    return if (changed) merged else incoming
}

/**
 * Two copies of one message disagree on its `seq` (D4): the held `seq` stays, and the caller reports
 * this instead of dropping the incoming value silently.
 */
data class MessageSeqConflict(
    val heldSeq: Long,
    val incomingSeq: Long,
)
