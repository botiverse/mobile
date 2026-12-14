package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RaftGlobalSearchPerfTelemetryTest {
    @Test
    fun normalizesSearchResultToClosedLowCardinalitySet() {
        assertEquals("ok", normalizeGlobalSearchPerfResult("ok items=12"))
        assertEquals("ok", normalizeGlobalSearchPerfResult("content items=1 total=1"))
        assertEquals("empty", normalizeGlobalSearchPerfResult("empty"))
        assertEquals("empty", normalizeGlobalSearchPerfResult("empty code=NO_MATCHES"))
        assertEquals("no_permission", normalizeGlobalSearchPerfResult("no_permission code=forbidden"))
        assertEquals("error", normalizeGlobalSearchPerfResult("error code=network"))
        assertEquals("exception", normalizeGlobalSearchPerfResult("exception"))
        assertEquals("stale_server", normalizeGlobalSearchPerfResult("stale_server"))
        assertEquals("stale_request", normalizeGlobalSearchPerfResult("stale_request"))
        assertEquals("other", normalizeGlobalSearchPerfResult("unexpected_secret_payload"))
    }

    @Test
    fun formatsStoreAndUiCommitLinesWithZeroPiiAndBothDurationKeys() {
        val storeLine =
            formatGlobalSearchPerfLogLine(
                durationMs = 142L,
                networkMs = 118L,
                refresh = true,
                result = "ok items=15",
                queryLength = 6,
            )
        assertEquals(
            "global_search_typeahead route=kuikly_home_search phase=global_search_typeahead " +
                "durationMs=142 duration_ms=142 network_ms=118 refresh=true result=ok queryLen=6",
            storeLine,
        )

        val uiLine =
            formatGlobalSearchUiCommitLogLine(
                durationMs = 158L,
                networkMs = 118L,
                recomposeLayoutMs = 16L,
                refresh = true,
                result = "ok",
                queryLength = 6,
            )
        assertEquals(
            "global_search_typeahead route=kuikly_home_search phase=global_search_typeahead " +
                "event=ui_committed durationMs=158 duration_ms=158 network_ms=118 " +
                "recompose_layout_ms=16 refresh=true result=ok queryLen=6",
            uiLine,
        )
        assertFalse(uiLine.contains("items="), "must normalize result without extra tokens")
    }

    @Test
    fun clampsNegativeDurationsAndQueryLength() {
        val line =
            formatGlobalSearchUiCommitLogLine(
                durationMs = -10L,
                networkMs = -3L,
                recomposeLayoutMs = -1L,
                refresh = false,
                result = "error code=500",
                queryLength = -4,
            )
        assertEquals(
            "global_search_typeahead route=kuikly_home_search phase=global_search_typeahead " +
                "event=ui_committed durationMs=0 duration_ms=0 network_ms=0 " +
                "recompose_layout_ms=0 refresh=false result=error queryLen=0",
            line,
        )
    }
}
