package build.raft.messagesync.core

/**
 * Pure-common Version-First Merge Lattice & non-body `threadId` evolution rules
 * (Unified Message Sync Engine RFC v9 §2.2 & §7).
 *
 * Strictly platform-agnostic: zero Android, iOS, Compose, SQLDelight, Ktor, or `:shared-data` imports.
 */

/** Completeness tier for Priority 3 same-version tie-breaking. */
enum class MessageFactCompleteness(val rank: Int) {
    PreviewStub(0),
    PartialRealtime(1),
    CanonicalFull(2),
}

/** Provenance tag stored on isolated message previews. */
enum class MessagePreviewSource(val wire: String) {
    ActivityReply("activity_reply"),
    ActivityParent("activity_parent"),
    ChannelReplySummary("channel_reply_summary"),
    ;

    companion object {
        fun fromWire(value: String): MessagePreviewSource? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Comparable version/body snapshot fed into [evaluateVersionFirstMerge]. */
data class MessageVersionSnapshot(
    val deletedAt: String? = null,
    val bodyRevision: String? = null,
    val editedAt: String? = null,
    val updatedAt: String? = null,
    val content: String = "",
    val completeness: MessageFactCompleteness = MessageFactCompleteness.CanonicalFull,
    val truncated: Boolean = false,
    /**
     * Explicit versionless flag (defaults to true when no deletion/version/timestamp metadata is present,
     * e.g. a legacy `InboxItem.parentMessagePreview` from a server before `slock#18192`).
     */
    val versionless: Boolean =
        deletedAt == null && bodyRevision == null && editedAt == null && updatedAt == null,
)

/** Exact decision produced by the Version-First Merge Lattice (RFC v9 §2.2). */
sealed interface MessageVersionMergeDecision {
    /** Discard incoming write; keep stored fact/preview untouched. */
    data object KeepStored : MessageVersionMergeDecision

    /**
     * Incoming version wins unconditionally.
     * - [needsFullHydration]: true when a truncated preview stub should still trigger background hydration.
     * - [deletePreview]: true when a canonical write supersedes any isolated preview row in the same tx.
     */
    data class AcceptIncoming(
        val needsFullHydration: Boolean = false,
        val deletePreview: Boolean = false,
    ) : MessageVersionMergeDecision

    /**
     * Rule B1 / C non-body guard: `incoming.updatedAt > stored.updatedAt` (or newer preview revision),
     * but normalized preview text matches the stored canonical body. Keep the stored `CanonicalFull` body
     * untouched and mark `needsFullHydration = true` for silent background metadata refresh.
     */
    data object KeepStoredBodyMarkNeedsFullHydration : MessageVersionMergeDecision

    /**
     * Rule A / B1 / C text-diff replacement: incoming preview is strictly newer AND its normalized text
     * genuinely differs from the stored canonical body. Surface the updated preview text and mark
     * `needsFullHydration = true` for silent background canonical refetch.
     */
    data object ReplaceDisplayedBodyWithPreviewAndHydrate : MessageVersionMergeDecision

    /**
     * Priority 3 same-version resolution (`CanonicalFull > PartialRealtime > PreviewStub`):
     * callers merge known fields over unknown fields and apply the `localRev` guard.
     */
    data class MergeSameVersion(
        val incomingWinsBody: Boolean,
        val deletePreview: Boolean,
    ) : MessageVersionMergeDecision
}

/**
 * Outcome of applying a message-row `threadId` update (RFC v9 §7: transient canonical fallback
 * `threadId` evolving to a server-materialized `localThreadChannelId`).
 *
 * Strictly a non-body update: updates `threadId` in place WITHOUT setting `needsFullHydration = true`
 * or triggering any body refetch.
 */
data class ThreadIdEvolutionOutcome(
    val effectiveThreadId: String?,
    val stalePreviewThreadIdToDelete: String?,
    val needsFullHydration: Boolean = false,
)

/**
 * Evaluates a `threadId` change on a message row (RFC v9 §7):
 * - Overwrites `threadId` in place without setting [ThreadIdEvolutionOutcome.needsFullHydration] = true.
 * - When a materialized local `threadId` replaces a different older `threadId`, returns the old
 *   `threadId` in [ThreadIdEvolutionOutcome.stalePreviewThreadIdToDelete] so callers delete any
 *   stale preview rows stored under the old `threadId` in the SAME SQLite transaction.
 */
fun evaluateThreadIdNonBodyEvolution(
    storedThreadId: String?,
    incomingThreadId: String?,
): ThreadIdEvolutionOutcome {
    val cleanStored = storedThreadId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanIncoming = incomingThreadId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanIncoming == null) {
        return ThreadIdEvolutionOutcome(
            effectiveThreadId = cleanStored,
            stalePreviewThreadIdToDelete = null,
            needsFullHydration = false,
        )
    }
    val staleOld = cleanStored?.takeIf { it != cleanIncoming }
    return ThreadIdEvolutionOutcome(
        effectiveThreadId = cleanIncoming,
        stalePreviewThreadIdToDelete = staleOld,
        needsFullHydration = false,
    )
}

/**
 * Normalizes a positive decimal bigint string (e.g. `"0012"` -> `"12"`, `"1"` -> `"1"`).
 * Returns null for blank, non-digit, zero, or negative inputs.
 */
fun normalizeCanonicalBodyRevision(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.all { it in '0'..'9' }) return null
    val stripped = trimmed.trimStart('0')
    return stripped.takeIf { it.isNotEmpty() }
}

/** Normalizes an optional ISO-8601 timestamp string (trimmed, non-blank). */
fun normalizeCanonicalTimestamp(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() }

/** Normalizes an optional retraction timestamp (`deletedAt`). */
fun normalizeCanonicalRetraction(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Pure-Kotlin ISO-8601 UTC / offset timestamp parser returning epoch milliseconds, or null if
 * malformed. Supports `YYYY-MM-DDTHH:MM:SS`, optional fractional seconds (1–9 digits), and `Z`
 * or `±HH:MM` / `±HHMM` timezone offsets with zero platform/java.time dependency.
 */
fun parseIso8601EpochMillisOrNull(raw: String?): Long? {
    val text = raw?.trim()?.takeIf { it.length >= 19 } ?: return null
    if (text[4] != '-' || text[7] != '-' || (text[10] != 'T' && text[10] != 't' && text[10] != ' ')) return null
    if (text[13] != ':' || text[16] != ':') return null
    val year = text.substring(0, 4).toIntOrNull() ?: return null
    val month = text.substring(5, 7).toIntOrNull() ?: return null
    val day = text.substring(8, 10).toIntOrNull() ?: return null
    val hour = text.substring(11, 13).toIntOrNull() ?: return null
    val minute = text.substring(14, 16).toIntOrNull() ?: return null
    val second = text.substring(17, 19).toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null

    var index = 19
    var millis = 0L
    if (index < text.length && text[index] == '.') {
        index += 1
        val fracStart = index
        while (index < text.length && text[index] in '0'..'9') index += 1
        val fracLen = index - fracStart
        if (fracLen == 0) return null
        val fracStr = text.substring(fracStart, index)
        millis = when {
            fracLen >= 3 -> fracStr.substring(0, 3).toLongOrNull() ?: return null
            fracLen == 2 -> (fracStr.toLongOrNull() ?: return null) * 10L
            else -> (fracStr.toLongOrNull() ?: return null) * 100L
        }
    }

    var offsetSeconds = 0L
    if (index < text.length) {
        val tzChar = text[index]
        when (tzChar) {
            'Z', 'z' -> {
                if (index + 1 != text.length) return null
            }
            '+', '-' -> {
                val sign = if (tzChar == '+') 1L else -1L
                val tzRest = text.substring(index + 1)
                val (tzH, tzM) = when {
                    tzRest.length == 5 && tzRest[2] == ':' ->
                        (tzRest.substring(0, 2).toIntOrNull() ?: return null) to
                            (tzRest.substring(3, 5).toIntOrNull() ?: return null)
                    tzRest.length == 4 ->
                        (tzRest.substring(0, 2).toIntOrNull() ?: return null) to
                            (tzRest.substring(2, 4).toIntOrNull() ?: return null)
                    tzRest.length == 2 ->
                        (tzRest.toIntOrNull() ?: return null) to 0
                    else -> return null
                }
                if (tzH !in 0..23 || tzM !in 0..59) return null
                offsetSeconds = sign * (tzH * 3600L + tzM * 60L)
            }
            else -> return null
        }
    }

    val days = daysFromCivilEpoch(year, month, day) ?: return null
    val totalSeconds = days * 86_400L + hour * 3600L + minute * 60L + second - offsetSeconds
    return totalSeconds * 1000L + millis
}

/** Howard Hinnant's civil-to-days-since-1970-01-01 algorithm with calendar day validation. */
private fun daysFromCivilEpoch(year: Int, month: Int, day: Int): Long? {
    val isLeap = (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
    val maxDay = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeap) 29 else 28
        else -> return null
    }
    if (day !in 1..maxDay) return null
    val y = (year - if (month <= 2) 1 else 0).toLong()
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}

/**
 * Arbitrary-precision numeric comparison of canonical positive decimal bigint strings
 * (e.g. `"10" > "9"`, `"100000000000000000000" > "99999999999999999999"`).
 * Never uses lexicographical string comparison.
 */
fun compareCanonicalBodyRevision(a: String, b: String): Int {
    val normA = requireNotNull(normalizeCanonicalBodyRevision(a)) { "Non-canonical bodyRevision: '$a'" }
    val normB = requireNotNull(normalizeCanonicalBodyRevision(b)) { "Non-canonical bodyRevision: '$b'" }
    val lengthDiff = normA.length.compareTo(normB.length)
    if (lengthDiff != 0) return lengthDiff
    return normA.compareTo(normB)
}

private val WHITESPACE_RUN_REGEX = Regex("\\s+")

/**
 * Normalizes message text for B1/C preview-vs-canonical body comparison:
 * trims surrounding whitespace and collapses internal whitespace runs (newlines, tabs, spaces)
 * to single ASCII spaces so single-line server previews match multiline canonical bodies cleanly.
 */
fun normalizeMessagePreviewText(text: String): String =
    text.trim().replace(WHITESPACE_RUN_REGEX, " ")

/** Strips trailing truncation ellipsis (`…` or `...`) and trailing whitespace from a normalized preview. */
fun stripPreviewEllipsis(normalizedPreview: String): String {
    var trimmed = normalizedPreview.trimEnd()
    while (trimmed.endsWith("\u2026") || trimmed.endsWith("...")) {
        trimmed = when {
            trimmed.endsWith("\u2026") -> trimmed.dropLast(1).trimEnd()
            else -> trimmed.dropLast(3).trimEnd()
        }
    }
    return trimmed
}

/**
 * RFC v9 §2.2 Rule B1 text-diff predicate:
 * - `truncated == false`: differs iff `normalize(preview) != normalize(stored)`
 * - `truncated == true`: differs iff `!normalize(stored).startsWith(stripEllipsis(normalize(preview)))`
 */
fun doesPreviewTextDifferFromCanonical(
    storedContent: String,
    previewContent: String,
    truncated: Boolean,
): Boolean {
    val normStored = normalizeMessagePreviewText(storedContent)
    val normPreview = normalizeMessagePreviewText(previewContent)
    if (!truncated) {
        return normPreview != normStored
    }
    val prefix = stripPreviewEllipsis(normPreview)
    if (prefix.isEmpty()) return false
    return !normStored.startsWith(prefix)
}

/**
 * Pure Version-First Merge Lattice (Unified Message Sync Engine RFC v9 §2.2):
 * 1. Priority 1: One-way tombstone (`deletedAt != null` wins forever).
 * 2. Priority 2: Authoritative `bodyRevision` (Case A), cross-key rules (B1/B2), fallback timestamps (Case C).
 * 3. Priority 3: Same-version completeness (`CanonicalFull > PartialRealtime > PreviewStub`).
 */
fun evaluateVersionFirstMerge(
    stored: MessageVersionSnapshot?,
    incoming: MessageVersionSnapshot,
): MessageVersionMergeDecision {
    val incomingIsCanonical = incoming.completeness != MessageFactCompleteness.PreviewStub
    if (stored == null) {
        return MessageVersionMergeDecision.AcceptIncoming(
            needsFullHydration = !incomingIsCanonical && incoming.truncated,
            deletePreview = incomingIsCanonical,
        )
    }

    val storedDeleted = normalizeCanonicalRetraction(stored.deletedAt) != null
    val incomingDeleted = normalizeCanonicalRetraction(incoming.deletedAt) != null

    // Priority 1: One-way tombstone (deletedAt != null wins forever).
    if (storedDeleted && !incomingDeleted) {
        return MessageVersionMergeDecision.KeepStored
    }
    if (!storedDeleted && incomingDeleted) {
        return MessageVersionMergeDecision.AcceptIncoming(
            needsFullHydration = false,
            deletePreview = incomingIsCanonical,
        )
    }
    if (storedDeleted && incomingDeleted) {
        return evaluatePriority3Completeness(stored, incoming)
    }

    val storedRev = normalizeCanonicalBodyRevision(stored.bodyRevision)
    val incomingRev = normalizeCanonicalBodyRevision(incoming.bodyRevision)
    val storedEditedMs = parseIso8601EpochMillisOrNull(normalizeCanonicalTimestamp(stored.editedAt))
    val incomingEditedMs = parseIso8601EpochMillisOrNull(normalizeCanonicalTimestamp(incoming.editedAt))
    val storedUpdatedMs = parseIso8601EpochMillisOrNull(normalizeCanonicalTimestamp(stored.updatedAt))
    val incomingUpdatedMs = parseIso8601EpochMillisOrNull(normalizeCanonicalTimestamp(incoming.updatedAt))

    // Priority 2 — Case A: both sides have authoritative bodyRevision.
    if (storedRev != null && incomingRev != null) {
        val revCmp = compareCanonicalBodyRevision(incomingRev, storedRev)
        return when {
            revCmp < 0 -> MessageVersionMergeDecision.KeepStored
            revCmp > 0 -> {
                if (!incomingIsCanonical && stored.completeness != MessageFactCompleteness.PreviewStub) {
                    if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                        MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                    } else {
                        MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                    }
                } else {
                    MessageVersionMergeDecision.AcceptIncoming(
                        needsFullHydration = !incomingIsCanonical && incoming.truncated,
                        deletePreview = incomingIsCanonical,
                    )
                }
            }
            else -> evaluatePriority3Completeness(stored, incoming)
        }
    }

    // Priority 2 — Case B1: stored has bodyRevision, incoming only has timestamp / preview.
    if (storedRev != null && incomingRev == null) {
        if (incoming.versionless) {
            return MessageVersionMergeDecision.KeepStored
        }
        if (!incomingIsCanonical) {
            // Never unconditionally overwrite CanonicalFull body based on updatedAt.
            if (incomingUpdatedMs != null && storedUpdatedMs != null && incomingUpdatedMs > storedUpdatedMs) {
                return if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                } else {
                    MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                }
            }
            return MessageVersionMergeDecision.KeepStored
        }
        // Incoming is canonical/partial without bodyRevision (e.g. older endpoint): compare editedAt if present.
        if (storedEditedMs != null && incomingEditedMs != null) {
            if (incomingEditedMs < storedEditedMs) return MessageVersionMergeDecision.KeepStored
            if (incomingEditedMs > storedEditedMs) {
                return MessageVersionMergeDecision.AcceptIncoming(deletePreview = true)
            }
        }
        return evaluatePriority3Completeness(stored, incoming)
    }

    // Priority 2 — Case B2: incoming has bodyRevision, stored only has timestamp / preview.
    if (storedRev == null && incomingRev != null) {
        if (incomingIsCanonical) {
            return MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = false,
                deletePreview = true,
            )
        }
        // Incoming is a PreviewStub with bodyRevision; stored is legacy canonical or preview without bodyRevision.
        return if (stored.completeness == MessageFactCompleteness.PreviewStub) {
            MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = incoming.truncated,
                deletePreview = false,
            )
        } else if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
        } else {
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
        }
    }

    // Priority 2 — Case C: neither side has bodyRevision.
    if (incoming.versionless) {
        // Versionless previews (e.g. legacy parentMessagePreview) only insert when nothing exists locally.
        return MessageVersionMergeDecision.KeepStored
    }

    // C1: Compare editedAt first (only set on actual body edits).
    if (incomingEditedMs != null && (storedEditedMs == null || incomingEditedMs > storedEditedMs)) {
        return if (!incomingIsCanonical && stored.completeness != MessageFactCompleteness.PreviewStub) {
            if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
            } else {
                MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
            }
        } else {
            MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = !incomingIsCanonical && incoming.truncated,
                deletePreview = incomingIsCanonical,
            )
        }
    }
    if (storedEditedMs != null && incomingEditedMs != null && incomingEditedMs < storedEditedMs) {
        return MessageVersionMergeDecision.KeepStored
    }

    // C2: No strictly newer editedAt -> apply B1 updatedAt + text-diff guard when incoming is preview.
    if (!incomingIsCanonical) {
        if (stored.completeness != MessageFactCompleteness.PreviewStub) {
            if (incomingUpdatedMs != null && storedUpdatedMs != null && incomingUpdatedMs > storedUpdatedMs) {
                return if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                } else {
                    MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                }
            }
            return MessageVersionMergeDecision.KeepStored
        }
        // Preview vs preview without bodyRevision: compare updatedAt.
        if (incomingUpdatedMs != null && storedUpdatedMs != null) {
            if (incomingUpdatedMs < storedUpdatedMs) return MessageVersionMergeDecision.KeepStored
            if (incomingUpdatedMs > storedUpdatedMs) {
                return MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = incoming.truncated)
            }
        } else if (incomingUpdatedMs != null && storedUpdatedMs == null) {
            return MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = incoming.truncated)
        }
    }

    // Priority 3: Same version -> completeness ordering.
    return evaluatePriority3Completeness(stored, incoming)
}

private fun evaluatePriority3Completeness(
    stored: MessageVersionSnapshot,
    incoming: MessageVersionSnapshot,
): MessageVersionMergeDecision {
    if (incoming.completeness.rank < stored.completeness.rank) {
        return MessageVersionMergeDecision.KeepStored
    }
    val incomingIsCanonical = incoming.completeness != MessageFactCompleteness.PreviewStub
    return MessageVersionMergeDecision.MergeSameVersion(
        incomingWinsBody = incoming.completeness.rank >= stored.completeness.rank,
        deletePreview = incomingIsCanonical,
    )
}
