package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadComposerFirstCharLatencyTest {
    @Test
    fun triggersOnlyOnEmptyToNonEmptyUserEditAndRearmsOnClear() {
        val tracker = ThreadComposerFirstCharLatencyTracker()

        // First character into empty composer triggers measurement.
        assertTrue(tracker.onUserTextChanged(previousText = "", nextText = "a"))
        // Subsequent typing while non-empty does not trigger.
        assertFalse(tracker.onUserTextChanged(previousText = "a", nextText = "ab"))
        assertFalse(tracker.onUserTextChanged(previousText = "ab", nextText = "a"))
        // Clearing back to empty re-arms without triggering.
        assertFalse(tracker.onUserTextChanged(previousText = "a", nextText = ""))
        // Next first character after clear triggers again.
        assertTrue(tracker.onUserTextChanged(previousText = "", nextText = "x"))
    }

    @Test
    fun programmaticDraftRestoreDisarmsAndProgrammaticClearRearms() {
        val tracker = ThreadComposerFirstCharLatencyTracker()

        // Draft restored with existing text: must not trigger on next user edit.
        tracker.syncProgrammaticText("restored draft")
        assertFalse(tracker.onUserTextChanged(previousText = "restored draft", nextText = "restored draft!"))

        // Programmatic clear after send re-arms for the next message.
        tracker.syncProgrammaticText("")
        assertTrue(tracker.onUserTextChanged(previousText = "", nextText = "h"))
    }

    @Test
    fun computesRollingPercentilesAndZeroPiiLogLine() {
        val tracker = ThreadComposerFirstCharLatencyTracker(maxSamples = 5)
        val first = tracker.recordSample(durationMs = 14L, keyToStateMs = 2L)
        assertEquals(14L, first.durationMs)
        assertEquals(2L, first.keyToStateMs)
        assertEquals(14L, first.p50Ms)
        assertEquals(14L, first.p95Ms)
        assertEquals(1, first.sampleCount)

        tracker.recordSample(durationMs = 10L, keyToStateMs = 1L)
        tracker.recordSample(durationMs = 20L, keyToStateMs = 3L)
        tracker.recordSample(durationMs = 40L, keyToStateMs = 4L)
        val fifth = tracker.recordSample(durationMs = 18L, keyToStateMs = 2L)
        // Sorted: [10, 14, 18, 20, 40] -> p50 = 18 (rank 3), p95 = 40 (rank 5)
        assertEquals(18L, fifth.p50Ms)
        assertEquals(40L, fifth.p95Ms)
        assertEquals(5, fifth.sampleCount)

        val line = formatFirstCharLatencyLogLine(fifth)
        assertEquals(
            "first_char_latency route=kuikly_thread phase=composer_first_char " +
                "durationMs=18 duration_ms=18 first_char_p50_ms=18 first_char_p95_ms=40 " +
                "key_to_state_ms=2 samples=5",
            line,
        )

        // Negative values clamp safely to 0 and rolling window stays bounded at maxSamples.
        val sixth = tracker.recordSample(durationMs = -5L, keyToStateMs = -2L)
        assertEquals(0L, sixth.durationMs)
        assertEquals(0L, sixth.keyToStateMs)
        assertEquals(5, sixth.sampleCount)
    }

    @Test
    fun volumePolicyKeepsFirstCharLatencyAndGlobalSearchLines() {
        val policy = RaftDiagnosticsVolumePolicy()
        for (i in 0 until 20) {
            val fc = policy.admit("info", "SlockPerf", "first_char_latency route=kuikly_thread duration_ms=12", i.toLong(), false)
            assertTrue(fc.persist, "first_char_latency sample #$i should not be rate-limited")
            val gs = policy.admit("info", "SlockPerf", "global_search_typeahead route=kuikly_home_search duration_ms=80", i.toLong(), false)
            assertTrue(gs.persist, "global_search_typeahead sample #$i should not be rate-limited")
            val verify = policy.admit("info", "SlockKuiklyVerify", "store_verify_enabled", i.toLong(), false)
            assertTrue(verify.persist, "SlockKuiklyVerify line #$i should be kept")
        }
    }
}
