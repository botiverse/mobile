package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Zero-PII performance telemetry for global search (`global_search_typeahead` contract in
 * `scripts/mobile_perf/scenarios.py`, `#wg-mobile-sync:#532`).
 *
 * Records only monotonic durations (`duration_ms`, `network_ms`, `recompose_layout_ms`),
 * closed-set outcome labels, and query length — never the query text or matching content.
 */
@RaftCoreInternalApi const val GLOBAL_SEARCH_PERF_TAG: String = "SlockPerf"
@RaftCoreInternalApi const val GLOBAL_SEARCH_PERF_PHASE: String = "global_search_typeahead"
@RaftCoreInternalApi const val GLOBAL_SEARCH_PERF_ROUTE: String = "kuikly_home_search"

data class GlobalSearchPerfMeasurement(
    val generation: Long,
    val durationMs: Long,
    val networkMs: Long,
    val refresh: Boolean,
    val result: String,
    val queryLength: Int,
)

@RaftCoreInternalApi fun normalizeGlobalSearchPerfResult(raw: String): String {
    val clean = raw.trim().lowercase()
    return when {
        clean.startsWith("ok") || clean.startsWith("content") -> "ok"
        clean.startsWith("empty") -> "empty"
        clean.startsWith("no_permission") -> "no_permission"
        clean.startsWith("error") -> "error"
        clean == "exception" -> "exception"
        clean == "stale_server" -> "stale_server"
        clean == "stale_request" -> "stale_request"
        else -> "other"
    }
}

/**
 * Formats the store-completion `SlockPerf` line for global search (`durationMs` / `duration_ms`
 * and `network_ms`), parsed identically on Android and iOS.
 */
@RaftCoreInternalApi fun formatGlobalSearchPerfLogLine(
    durationMs: Long,
    networkMs: Long,
    refresh: Boolean,
    result: String,
    queryLength: Int,
    routeName: String = GLOBAL_SEARCH_PERF_ROUTE,
): String {
    val safeRoute = routeName.trim().ifBlank { GLOBAL_SEARCH_PERF_ROUTE }
    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val safeNetworkMs = networkMs.coerceAtLeast(0L)
    val safeQueryLen = queryLength.coerceAtLeast(0)
    val safeResult = normalizeGlobalSearchPerfResult(result)
    return buildString {
        append(GLOBAL_SEARCH_PERF_PHASE)
        append(" route=").append(safeRoute)
        append(" phase=").append(GLOBAL_SEARCH_PERF_PHASE)
        append(" durationMs=").append(safeDurationMs)
        append(" duration_ms=").append(safeDurationMs)
        append(" network_ms=").append(safeNetworkMs)
        append(" refresh=").append(refresh)
        append(" result=").append(safeResult)
        append(" queryLen=").append(safeQueryLen)
    }
}

/**
 * Formats the UI frame-commit `SlockPerf` line emitted once the search results finish
 * recomposing and drawing (`recompose_layout_ms` + end-to-end `duration_ms`).
 */
@RaftCoreInternalApi fun formatGlobalSearchUiCommitLogLine(
    durationMs: Long,
    networkMs: Long,
    recomposeLayoutMs: Long,
    refresh: Boolean,
    result: String,
    queryLength: Int,
    routeName: String = GLOBAL_SEARCH_PERF_ROUTE,
): String {
    val safeRoute = routeName.trim().ifBlank { GLOBAL_SEARCH_PERF_ROUTE }
    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val safeNetworkMs = networkMs.coerceAtLeast(0L)
    val safeRecomposeMs = recomposeLayoutMs.coerceAtLeast(0L)
    val safeQueryLen = queryLength.coerceAtLeast(0)
    val safeResult = normalizeGlobalSearchPerfResult(result)
    return buildString {
        append(GLOBAL_SEARCH_PERF_PHASE)
        append(" route=").append(safeRoute)
        append(" phase=").append(GLOBAL_SEARCH_PERF_PHASE)
        append(" event=ui_committed")
        append(" durationMs=").append(safeDurationMs)
        append(" duration_ms=").append(safeDurationMs)
        append(" network_ms=").append(safeNetworkMs)
        append(" recompose_layout_ms=").append(safeRecomposeMs)
        append(" refresh=").append(refresh)
        append(" result=").append(safeResult)
        append(" queryLen=").append(safeQueryLen)
    }
}
