package build.raft.messagesync.core

/**
 * Pure-common Segment coalescing, Scope coverage summary, and Gap-driven fetch planner
 * (Unified Message Sync Engine RFC v9 Phase 2a).
 *
 * Strictly pure common Kotlin with ZERO platform, UI, SQLite, MMKV, or transport dependencies.
 */

/** Aggregated local coverage truth derived from proven [SyncMessageSegment]s and local counts. */
data class ScopeCoverageSummary(
    val reachesOldest: Boolean,
    val headAtVerify: Boolean,
    val highestCoveredSeq: Long?,
    val lowestCoveredSeq: Long?,
    val hasOlderGap: Boolean,
    val hasNewerGap: Boolean,
    val segmentCount: Int,
    val hasLocalCoverage: Boolean,
)

/** Viewport navigation / paging request evaluated by [planScopeGapFetch]. */
sealed interface ViewportGapRequest {
    data object Latest : ViewportGapRequest
    data class Older(val oldestLoadedSeq: Long) : ViewportGapRequest
    data class Newer(val newestLoadedSeq: Long) : ViewportGapRequest
    data class Anchor(val anchorMessageId: String, val anchorSeq: Long?) : ViewportGapRequest
}

/** Input to [planScopeGapFetch]. */
data class ScopeGapPlanInput(
    val segments: List<SyncMessageSegment>,
    val request: ViewportGapRequest,
    val localCanonicalCount: Int = 0,
    val localPreviewCount: Int = 0,
    val knownReplyCount: Int? = null,
    val historyLimited: Boolean = false,
    val hasPendingNewerHint: Boolean = false,
)

/** Gap-driven fetch decision returned by [planScopeGapFetch]. */
sealed interface ScopeGapFetchPlan {
    /** Proven local segment already satisfies the request — skip redundant network fetch. */
    data object CoveredLocally : ScopeGapFetchPlan

    /** Initial / latest open: silent calibration when local coverage exists, visible loader otherwise. */
    data class FetchLatest(val silentCalibration: Boolean) : ScopeGapFetchPlan

    /** Older paging gap below [beforeSeq], optionally bounded below by an existing island at [targetStopSeq]. */
    data class FetchBefore(val beforeSeq: Long, val targetStopSeq: Long?) : ScopeGapFetchPlan

    /** Newer paging gap above [afterSeq], optionally bounded above by an existing island at [targetStopSeq]. */
    data class FetchAfter(val afterSeq: Long, val targetStopSeq: Long?) : ScopeGapFetchPlan

    /** Anchor message is not covered by any proven local segment — fetch context from server. */
    data class FetchContext(val anchorMessageId: String) : ScopeGapFetchPlan
}

private val SyncMessageSegment.effectiveLowSeq: Long
    get() = if (reachesOldest) 0L else lowSeq

private val SyncMessageSegment.isEmptyBaseline: Boolean
    get() = reachesOldest && lowSeq == 0L && highSeq == 0L

private fun segmentsOverlapOrTouch(a: SyncMessageSegment, b: SyncMessageSegment): Boolean {
    val aUpperReach = if (a.highSeq == Long.MAX_VALUE) Long.MAX_VALUE else a.highSeq + 1L
    val bUpperReach = if (b.highSeq == Long.MAX_VALUE) Long.MAX_VALUE else b.highSeq + 1L
    return b.effectiveLowSeq <= aUpperReach && a.effectiveLowSeq <= bUpperReach
}

private fun mergeJoiningSegments(a: SyncMessageSegment, b: SyncMessageSegment): SyncMessageSegment {
    val high = maxOf(a.highSeq, b.highSeq)
    val low =
        when {
            a.isEmptyBaseline && !b.isEmptyBaseline -> b.lowSeq
            b.isEmptyBaseline && !a.isEmptyBaseline -> a.lowSeq
            else -> minOf(a.lowSeq, b.lowSeq)
        }
    // RFC v9 §1.1: headAtVerify is preserved ONLY if a constituent reaching the merged highSeq had it.
    val headAtVerify =
        (a.highSeq == high && a.headAtVerify) || (b.highSeq == high && b.headAtVerify)
    return SyncMessageSegment(
        lowSeq = low,
        highSeq = high,
        reachesOldest = a.reachesOldest || b.reachesOldest,
        headAtVerify = headAtVerify,
    )
}

/**
 * Normalizes [segments] into a sorted, non-overlapping, non-contiguous list ascending by `lowSeq`.
 * Strictly enforces RFC v9 §1.1: `headAtVerify` is only retained on the highest contiguous tail
 * segment and is never promoted or kept on a strictly older segment.
 */
fun normalizeSyncSegments(segments: List<SyncMessageSegment>): List<SyncMessageSegment> {
    if (segments.isEmpty()) return emptyList()
    val valid = segments.filter { it.lowSeq >= 0L && it.lowSeq <= it.highSeq }
    if (valid.isEmpty()) return emptyList()

    var current = emptyList<SyncMessageSegment>()
    for (segment in valid) {
        var merged = segment
        var pending = current
        val kept = mutableListOf<SyncMessageSegment>()
        while (true) {
            val (joined, apart) = pending.partition { segmentsOverlapOrTouch(it, merged) }
            if (joined.isEmpty()) {
                kept += apart
                break
            }
            merged = joined.fold(merged, ::mergeJoiningSegments)
            pending = apart
        }
        current = (kept + merged).sortedWith(compareBy<SyncMessageSegment> { it.lowSeq }.thenBy { it.highSeq })
    }

    if (current.size <= 1) return current
    val lastIndex = current.lastIndex
    return current.mapIndexed { index, segment ->
        if (index < lastIndex && segment.headAtVerify) {
            segment.copy(headAtVerify = false)
        } else {
            segment
        }
    }
}

/**
 * Coalesces [incoming] into [existing], returning normalized segments sorted ascending by `lowSeq`.
 *
 * Invariants (RFC v9 §1.1):
 * - Overlapping or contiguous segments (`a.highSeq + 1 >= b.lowSeq`) merge into one segment.
 * - `reachesOldest` is true iff at least one merged constituent reached oldest.
 * - `headAtVerify` is preserved ONLY on the highest contiguous tail segment and never wrongly
 *   promoted to an older segment or across a non-head tail extension.
 */
fun mergeSyncSegments(
    existing: List<SyncMessageSegment>,
    incoming: SyncMessageSegment,
): List<SyncMessageSegment> {
    if (incoming.lowSeq < 0L || incoming.lowSeq > incoming.highSeq) {
        return normalizeSyncSegments(existing)
    }
    return normalizeSyncSegments(existing + incoming)
}

/**
 * Derives a [ScopeCoverageSummary] from proven [segments] and local counts.
 *
 * Invariants (RFC v9 §1.1):
 * - Free-plan `historyLimited == true` NEVER claims `reachesOldest == true`.
 * - `knownReplyCount` is a soft UI hint only and NEVER promotes `reachesOldest`.
 */
fun deriveScopeCoverageSummary(
    segments: List<SyncMessageSegment>,
    localCanonicalCount: Int,
    localPreviewCount: Int,
    knownReplyCount: Int?,
    historyLimited: Boolean,
): ScopeCoverageSummary {
    val normalized = normalizeSyncSegments(segments)
    val safeCanonical = localCanonicalCount.coerceAtLeast(0)
    val safePreview = localPreviewCount.coerceAtLeast(0)
    val highestSegment = normalized.lastOrNull()
    val lowestSegment = normalized.firstOrNull()

    // Contiguous head coverage reaches oldest only when the highest (and therefore sole) segment
    // has reachesOldest == true and the server did not report historyLimited.
    val reachesOldest = !historyLimited && highestSegment != null && highestSegment.reachesOldest && normalized.size == 1
    val headAtVerify = highestSegment?.headAtVerify == true
    val hasEmptyBaseline = normalized.any { it.isEmptyBaseline }
    val hasLocalCoverage = safeCanonical > 0 || safePreview > 0 || hasEmptyBaseline

    // knownReplyCount is deliberately accepted as a soft hint for callers/parity without ever
    // overriding proven segment coverage or setting reachesOldest.
    @Suppress("UNUSED_EXPRESSION")
    knownReplyCount

    return ScopeCoverageSummary(
        reachesOldest = reachesOldest,
        headAtVerify = headAtVerify,
        highestCoveredSeq = highestSegment?.highSeq,
        lowestCoveredSeq = lowestSegment?.lowSeq,
        hasOlderGap = !reachesOldest,
        hasNewerGap = !headAtVerify,
        segmentCount = normalized.size,
        hasLocalCoverage = hasLocalCoverage,
    )
}

private fun coveringSegmentForSeq(
    normalized: List<SyncMessageSegment>,
    seq: Long,
): SyncMessageSegment? =
    normalized.firstOrNull { segment -> seq in segment.effectiveLowSeq..segment.highSeq }

/**
 * Pure gap-driven fetch planner for older paging, newer paging, anchor jumps, and initial/latest opens.
 */
fun planScopeGapFetch(input: ScopeGapPlanInput): ScopeGapFetchPlan {
    val normalized = normalizeSyncSegments(input.segments)
    return when (val request = input.request) {
        ViewportGapRequest.Latest -> {
            val summary =
                deriveScopeCoverageSummary(
                    segments = normalized,
                    localCanonicalCount = input.localCanonicalCount,
                    localPreviewCount = input.localPreviewCount,
                    knownReplyCount = input.knownReplyCount,
                    historyLimited = input.historyLimited,
                )
            ScopeGapFetchPlan.FetchLatest(silentCalibration = summary.hasLocalCoverage)
        }

        is ViewportGapRequest.Older -> {
            val covering = coveringSegmentForSeq(normalized, request.oldestLoadedSeq)
            if (covering != null && covering.reachesOldest && !input.historyLimited) {
                return ScopeGapFetchPlan.CoveredLocally
            }
            val lowerSegment =
                normalized.lastOrNull { segment ->
                    segment != covering && segment.highSeq < request.oldestLoadedSeq
                }
            ScopeGapFetchPlan.FetchBefore(
                beforeSeq = request.oldestLoadedSeq,
                targetStopSeq = lowerSegment?.highSeq,
            )
        }

        is ViewportGapRequest.Newer -> {
            val covering = coveringSegmentForSeq(normalized, request.newestLoadedSeq)
            if (covering != null && covering.headAtVerify && !input.hasPendingNewerHint) {
                return ScopeGapFetchPlan.CoveredLocally
            }
            val upperSegment =
                normalized.firstOrNull { segment ->
                    segment != covering && segment.lowSeq > request.newestLoadedSeq
                }
            ScopeGapFetchPlan.FetchAfter(
                afterSeq = request.newestLoadedSeq,
                targetStopSeq = upperSegment?.lowSeq,
            )
        }

        is ViewportGapRequest.Anchor -> {
            val anchorSeq = request.anchorSeq
            val covered =
                anchorSeq != null &&
                    anchorSeq >= 1L &&
                    normalized.any { segment -> !segment.isEmptyBaseline && anchorSeq in segment.lowSeq..segment.highSeq }
            if (covered) {
                ScopeGapFetchPlan.CoveredLocally
            } else {
                ScopeGapFetchPlan.FetchContext(anchorMessageId = request.anchorMessageId)
            }
        }
    }
}
