package build.raft.messagesync.core

/**
 * Pure-common whole-window replacement diff classifier (Unified Message Sync Engine,
 * `#proj-desktop:#72` / `desktop.boot-first-paint.v1` cross-client parity contract).
 *
 * Compares a cached top window against an authoritative fresh server window (both sorted
 * ascending by `seq`):
 * - [Unchanged]: exact same message sequence and canonical fields.
 * - [Appended]: existing cached prefix is non-empty and preserved verbatim at indices
 *   `0 until previous.size`, with strictly newer message(s) appended at the tail.
 * - [Changed]: any in-window edit, deletion/retraction, eviction, reorder, or emptying of a
 *   cached window (requiring whole-window replacement with zero ghost rows left behind).
 */
enum class MessageWindowDiffKind(val wire: String) {
    Unchanged("unchanged"),
    Appended("appended"),
    Changed("changed"),
}

/** Language-agnostic canonical row projection for whole-window diff classification. */
data class MessageWindowRowSnapshot(
    val id: String,
    val seq: Long,
    val content: String,
    val bodyRevision: String? = null,
    val editedAt: String? = null,
    val deletedAt: String? = null,
)

/** Result of evaluating a whole-window replacement of a cached top window with a fresh server window. */
data class MessageWindowReplacementResult(
    val diffKind: MessageWindowDiffKind,
    val resultingWindow: List<MessageWindowRowSnapshot>,
    val appendedMessageIds: List<String>,
    val evictedMessageIds: List<String>,
    val segment: SyncMessageSegment?,
)

/** Classifies how [fresh] differs from [previous] (both ascending by `seq`). */
fun classifyMessageWindowDiff(
    previous: List<MessageWindowRowSnapshot>,
    fresh: List<MessageWindowRowSnapshot>,
): MessageWindowDiffKind {
    if (previous == fresh) return MessageWindowDiffKind.Unchanged
    if (
        previous.isNotEmpty() &&
        fresh.size > previous.size &&
        fresh.subList(0, previous.size) == previous
    ) {
        return MessageWindowDiffKind.Appended
    }
    return MessageWindowDiffKind.Changed
}

/**
 * Evaluates a whole-window top replacement of [previous] by [fresh] under server window [proof].
 *
 * Whole-window replacement never leaves ghost rows from [previous] that are absent in [fresh],
 * and preserves empty-baseline + `headAtVerify` segment proof when [fresh] is empty and
 * `coveredAfterSeq == 0 && coveredThroughSeq == 0 && completeThroughLatest && !historyLimited`.
 */
fun evaluateWholeWindowReplacement(
    previous: List<MessageWindowRowSnapshot>,
    fresh: List<MessageWindowRowSnapshot>,
    proof: MessageWindowProof,
): MessageWindowReplacementResult {
    val diffKind = classifyMessageWindowDiff(previous = previous, fresh = fresh)
    val freshIds = fresh.mapTo(LinkedHashSet()) { it.id }
    val evicted = previous.mapNotNull { row -> row.id.takeIf { it !in freshIds } }
    val appended =
        if (diffKind == MessageWindowDiffKind.Appended) {
            fresh.subList(previous.size, fresh.size).map { it.id }
        } else {
            emptyList()
        }
    return MessageWindowReplacementResult(
        diffKind = diffKind,
        resultingWindow = fresh.toList(),
        appendedMessageIds = appended,
        evictedMessageIds = evicted,
        segment = evaluateMessageWindowSegment(proof),
    )
}
