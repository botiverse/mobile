package build.raft.app

import build.raft.app.thread.ThreadBottomScrollPaddingListItemKey
import build.raft.app.thread.ThreadOpenFrameInputs
import build.raft.app.thread.ThreadOpenFrameRows
import build.raft.app.thread.ThreadOpenShiftCause
import build.raft.app.thread.ThreadOpenTraceSession
import build.raft.app.thread.isThreadOpenPersistentChromeKey
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * #proj-mobile:#601 trace fields: `tail_gap_rows` (how many messages the network answer put below
 * the newest message the list was positioned on), `rekeyed_rows` (visible rows that came back
 * under another key: the same message re-keyed) and `held_key_rows`.
 */
class ThreadOpenTailGapTraceTest {
    private data class Row(val key: Any, val offset: Int, val size: Int, val messageId: String?)

    private class Rows(var rows: List<Row>) : ThreadOpenFrameRows {
        override val count: Int
            get() = rows.size
        override val totalItems: Int
            get() = rows.size
        override val viewportWidth: Int = 400
        override val viewportHeight: Int = 800
        override val contentPadding: Int = 0

        override fun key(index: Int): Any = rows[index].key

        override fun offset(index: Int): Int = rows[index].offset

        override fun size(index: Int): Int = rows[index].size

        override fun isPersistentChromeKey(key: Any): Boolean = isThreadOpenPersistentChromeKey(key)

        override fun messageId(key: Any): String? = rows.firstOrNull { it.key == key }?.messageId
    }

    private fun session(now: () -> Long) =
        ThreadOpenTraceSession(
            surfaceKind = "channel",
            openKind = "latest",
            sampleRate = 1.0,
            recordCondition = "trace_sample",
            viewKey = "view-601",
            nowMs = now,
            nowEpochMs = { 1_794_391_200_000L + now() },
            random = Random(601),
        )

    private fun bottomUp(vararg ids: String, keyOf: (String) -> String = { "thread-page:$it" }): List<Row> {
        // Reverse layout: the padding row at the bottom, the newest message just above it.
        val rows = mutableListOf(Row(ThreadBottomScrollPaddingListItemKey, 768, 32, null))
        ids.reversed().forEachIndexed { i, id -> rows += Row(keyOf(id), 668 - i * 100, 100, id) }
        return rows
    }

    @Test
    fun networkAnswerBelowAPositionedStaleTailRecordsTheGap() {
        var now = 0L
        val trace = session { now }
        var loaded = listOf("m1", "m2", "m3")
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 1f
                status = "content"
                messageRows = 3
                durableLastKnown = true
                backgroundRefreshing = true
                positioned = true
                newestMessageId = "m3"
                messagesNewerThan = { id -> loaded.indexOf(id).let { if (it < 0) -1 else loaded.size - 1 - it } }
            }
        trace.onFrame(Rows(bottomUp("m1", "m2", "m3")), inputs)
        now = 16
        // The network page: two newer messages, pushing the cached tail up (no owner scrolled).
        loaded = listOf("m1", "m2", "m3", "m4", "m5")
        inputs.backgroundRefreshing = false
        inputs.durableLastKnown = false
        inputs.messageRows = 5
        inputs.newestMessageId = "m5"
        trace.onFrame(Rows(bottomUp("m1", "m2", "m3", "m4", "m5")), inputs)

        assertEquals(2, trace.tailGapRows)
        assertEquals(ThreadOpenShiftCause.ContentInsert, trace.shiftCauseAt(0))
        assertEquals(2, trace.summaryAttrs()["tail_gap_rows"])
        assertEquals(0, trace.summaryAttrs()["rekeyed_rows"])
    }

    @Test
    fun swappedWindowRecordsAnUnknownGap() {
        var now = 0L
        val trace = session { now }
        var loaded = listOf("m1", "m2")
        val inputs =
            ThreadOpenFrameInputs().apply {
                status = "content"
                messageRows = 2
                backgroundRefreshing = true
                positioned = true
                newestMessageId = "m2"
                messagesNewerThan = { id -> loaded.indexOf(id).let { if (it < 0) -1 else loaded.size - 1 - it } }
            }
        trace.onFrame(Rows(bottomUp("m1", "m2")), inputs)
        now = 16
        loaded = listOf("m50", "m51")
        inputs.backgroundRefreshing = false
        inputs.newestMessageId = "m51"
        trace.onFrame(Rows(bottomUp("m50", "m51")), inputs)

        assertEquals(-1, trace.tailGapRows)
        assertEquals(ThreadOpenShiftCause.ContentReplace, trace.shiftCauseAt(0))
    }

    @Test
    fun positionedOnlyAfterTheAnswerRecordsNoGap() {
        var now = 0L
        val trace = session { now }
        val inputs =
            ThreadOpenFrameInputs().apply {
                status = "loading"
                backgroundRefreshing = true
                positioned = false
            }
        trace.onFrame(Rows(bottomUp("m1")), inputs)
        now = 16
        inputs.status = "content"
        inputs.backgroundRefreshing = false
        inputs.positioned = true
        inputs.newestMessageId = "m1"
        trace.onFrame(Rows(bottomUp("m1")), inputs)

        assertNull(trace.tailGapRows)
        assertFalse("tail_gap_rows" in trace.summaryAttrs())
    }

    @Test
    fun sameMessagesUnderNewKeysCountAsRekeyedRows() {
        var now = 0L
        val trace = session { now }
        val inputs =
            ThreadOpenFrameInputs().apply {
                status = "content"
                messageRows = 3
                backgroundRefreshing = true
                positioned = true
                heldKeyRows = 0
            }
        trace.onFrame(Rows(bottomUp("m1", "m2", "m3")), inputs)
        now = 16
        inputs.heldKeyRows = 2
        // Same messages, same places, other keys (id key -> random key).
        trace.onFrame(Rows(bottomUp("m1", "m2", "m3") { "thread-page:random:r-$it" }), inputs)

        assertEquals(3, trace.rekeyedRows)
        assertEquals(ThreadOpenShiftCause.ContentReplace, trace.shiftCauseAt(0))
        assertEquals(3, trace.summaryAttrs()["rekeyed_rows"])
        assertEquals(2, trace.summaryAttrs()["held_key_rows"])
    }
}
