package build.raft.app

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.ThreadDeliveredMessage
import build.raft.app.thread.ThreadOpenGapHold
import build.raft.app.thread.ThreadOpenGapHoldBoundMs
import build.raft.app.thread.ThreadOpenGapHoldEnd
import build.raft.app.thread.isBehindDeliveredMessage
import build.raft.app.thread.isStaleStandIn
import build.raft.app.thread.toThreadTimelineSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#601: a local copy that misses a message realtime / a resume delivered is known to be
 * behind, and the open gap hold keeps a stale durable stand-in from being positioned as the latest
 * until the network page lands (bounded from the open).
 */
class ThreadOpenGapHoldTest {
    @Test
    fun aCopyMissingTheDeliveredMessageIsBehind() {
        val copy = payload(message("m1", seq = 10), message("m2", seq = 20))

        assertTrue(copy.isBehindDeliveredMessage(ThreadDeliveredMessage("m3", seq = 30)))
        assertFalse(copy.isBehindDeliveredMessage(ThreadDeliveredMessage("m2", seq = 20)))
        // Held by seq: the delivered message was hidden or deleted from this copy.
        assertFalse(copy.isBehindDeliveredMessage(ThreadDeliveredMessage("gone", seq = 15)))
        assertFalse(copy.isBehindDeliveredMessage(null))
        assertFalse(payload().isBehindDeliveredMessage(ThreadDeliveredMessage("m3", seq = 30)))
    }

    @Test
    fun theStoreKeepsTheNewestDeliveredMessagePerConversation() {
        val store = SharedThreadPayloadStore()
        store.recordDeliveredMessage("s1", "c1", "owner", "m5", seq = 50)
        store.recordDeliveredMessage("s1", "c1", "owner", "m4", seq = 40)
        store.recordDeliveredMessage("s1", "c2", "owner", "x1", seq = 7)

        assertEquals(ThreadDeliveredMessage("m5", 50), store.latestDeliveredMessage("s1", "c1", "owner"))
        assertEquals(ThreadDeliveredMessage("x1", 7), store.latestDeliveredMessage("s1", "c2", "owner"))
        assertNull(store.latestDeliveredMessage("s1", "c1", "other-owner"))
        store.dropServer("s1")
        assertNull(store.latestDeliveredMessage("s1", "c1", "owner"))
    }

    @Test
    fun holdEndsWhenTheNetworkPageReplacesTheStandIn() {
        var now = 1_000L
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 1_000L, nowMs = { now })
        val stale = payload(message("m1", seq = 1)).copy(durableLastKnown = true, durableTailGapKnown = true).toThreadTimelineSlice()
        assertTrue(stale.isStaleStandIn())

        now = 1_100L
        assertEquals(ThreadOpenGapHoldBoundMs - 100L, hold.remainingMs(stale))
        now = 1_250L
        val network = payload(message("m1", seq = 1), message("m2", seq = 2)).toThreadTimelineSlice()
        assertEquals(0L, hold.remainingMs(network))

        assertEquals(ThreadOpenGapHoldEnd.Network, hold.end)
        assertEquals(150L, hold.heldMs)
        assertTrue(hold.sawTailGap)
        assertFalse(hold.timedOut)
    }

    @Test
    fun holdIsBoundedFromTheOpen() {
        var now = 1_000L
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 900L, nowMs = { now })
        val stale = payload(message("m1", seq = 1)).copy(durableLastKnown = true, durableTailGapKnown = true).toThreadTimelineSlice()

        assertEquals(300L, hold.remainingMs(stale))
        now = 1_300L
        assertEquals(0L, hold.remainingMs(stale))
        assertTrue(hold.timedOut)
        assertEquals(300L, hold.heldMs)
        // Ended once: later frames never hold again.
        assertEquals(0L, hold.remainingMs(stale))
    }

    @Test
    fun noHoldWhenDisabledOrNotStale() {
        val stale = payload(message("m1", seq = 1)).copy(durableLastKnown = true, durableTailGapKnown = true).toThreadTimelineSlice()
        val disabled = ThreadOpenGapHold(enabled = false, openedAtMs = 0L, nowMs = { 10L })
        assertEquals(0L, disabled.remainingMs(stale))
        assertTrue(disabled.sawTailGap)
        assertNull(disabled.end)

        val fresh = ThreadOpenGapHold(enabled = true, openedAtMs = 0L, nowMs = { 10L })
        // A tail-gap mark on a network payload means nothing: only the durable stand-in holds.
        val network = payload(message("m1", seq = 1)).copy(durableTailGapKnown = true).toThreadTimelineSlice()
        assertEquals(0L, fresh.remainingMs(network))
        assertNull(fresh.end)
        assertEquals(0L, fresh.heldMs)
    }

    private fun payload(vararg messages: RaftThreadMessageItem): RaftThreadScreenPayload =
        RaftThreadScreenPayload(status = "content", messages = messages.toList())

    private fun message(id: String, seq: Long): RaftThreadMessageItem =
        RaftThreadMessageItem(id = id, authorId = "u1", authorName = "Artin", body = "body $id", seq = seq)
}
