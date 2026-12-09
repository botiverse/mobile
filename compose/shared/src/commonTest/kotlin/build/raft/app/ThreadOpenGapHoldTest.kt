package build.raft.app

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.ThreadDeliveredMessage
import build.raft.app.thread.ThreadOpenGapHold
import build.raft.app.thread.ThreadOpenGapHoldBoundMs
import build.raft.app.thread.ThreadOpenGapHoldEnd
import build.raft.app.thread.ThreadOpenGapHoldSignal
import build.raft.app.thread.isBehindDeliveredMessage
import build.raft.app.thread.isStaleStandIn
import build.raft.app.thread.previewStubPastStoredTail
import build.raft.app.thread.toThreadTimelineSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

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
    fun aCopyWithNoServerSeqIsNotBehindJustForThat() {
        val delivered = ThreadDeliveredMessage("m3", seq = 30)
        // Only seq-less stubs (an Activity preview, a pending send): nothing proves it misses m3.
        assertFalse(payload(message("stub", seq = null)).isBehindDeliveredMessage(delivered))
        // A seq-less row beside an older server row still counts the server row.
        assertTrue(payload(message("m1", seq = 10), message("stub", seq = null)).isBehindDeliveredMessage(delivered))
    }

    @Test
    fun aNetworkPageClearsTheDeliveredRecordKnownWhenItWasRequested() {
        val store = SharedThreadPayloadStore()
        store.recordDeliveredMessage("s1", "c1", "owner", "m5", seq = 50)
        store.clearDeliveredMessageUpTo("s1", "c1", "owner", upToSeq = 50)
        assertNull(store.latestDeliveredMessage("s1", "c1", "owner"))

        // A message delivered while the page was in flight is newer than the page: kept.
        store.recordDeliveredMessage("s1", "c1", "owner", "m6", seq = 60)
        store.clearDeliveredMessageUpTo("s1", "c1", "owner", upToSeq = 50)
        assertEquals(ThreadDeliveredMessage("m6", 60), store.latestDeliveredMessage("s1", "c1", "owner"))
        // Nothing was known when the page was requested: nothing to clear.
        store.clearDeliveredMessageUpTo("s1", "c1", "owner", upToSeq = null)
        assertEquals(ThreadDeliveredMessage("m6", 60), store.latestDeliveredMessage("s1", "c1", "owner"))
        // Other conversations are untouched.
        store.recordDeliveredMessage("s1", "c2", "owner", "x1", seq = 7)
        store.clearDeliveredMessageUpTo("s1", "c1", "owner", upToSeq = 60)
        assertNull(store.latestDeliveredMessage("s1", "c1", "owner"))
        assertEquals(ThreadDeliveredMessage("x1", 7), store.latestDeliveredMessage("s1", "c2", "owner"))
    }

    @Test
    fun theHoldDelaysTheInitialPositioningUntilTheBound() = runTest {
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 0L, nowMs = { testScheduler.currentTime })
        val signals = MutableStateFlow(ThreadOpenGapHoldSignal(standInStale = true, userScrolling = false, userNavigationCount = 0))
        val positioned = startHold(hold, signals)

        advanceTimeBy(ThreadOpenGapHoldBoundMs - 1L)
        runCurrent()
        // Still held: the bottom anchor has not run.
        assertFalse(positioned.isCompleted)

        advanceTimeBy(2L)
        runCurrent()
        assertFalse(positioned.await(), "the bound passed: position as today")
        assertEquals(ThreadOpenGapHoldEnd.Timeout, hold.end)
    }

    @Test
    fun theHoldEndsWhenTheNetworkPageLands() = runTest {
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 0L, nowMs = { testScheduler.currentTime })
        val signals = MutableStateFlow(ThreadOpenGapHoldSignal(standInStale = true, userScrolling = false, userNavigationCount = 0))
        val positioned = startHold(hold, signals) { signals.value.standInStale }

        advanceTimeBy(120L)
        runCurrent()
        assertFalse(positioned.isCompleted)
        signals.value = signals.value.copy(standInStale = false)
        runCurrent()
        assertFalse(positioned.await())
        assertEquals(ThreadOpenGapHoldEnd.Network, hold.end)
        assertEquals(120L, hold.heldMs)
    }

    @Test
    fun aDragOrFlingDuringTheHoldLeavesTheListWhereTheUserTookIt() = runTest {
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 0L, nowMs = { testScheduler.currentTime })
        val signals = MutableStateFlow(ThreadOpenGapHoldSignal(standInStale = true, userScrolling = false, userNavigationCount = 0))
        val userOwned = startHold(hold, signals)

        advanceTimeBy(100L)
        runCurrent()
        // A drag starts and is released (its fling ends) well within the bound.
        signals.value = signals.value.copy(userScrolling = true)
        runCurrent()
        signals.value = signals.value.copy(userScrolling = false)
        advanceTimeBy(ThreadOpenGapHoldBoundMs)
        runCurrent()

        assertTrue(userOwned.await(), "the bottom anchor must not yank the list back after a drag")
        assertEquals(ThreadOpenGapHoldEnd.User, hold.end)
        assertEquals(100L, hold.heldMs)
    }

    @Test
    fun anExplicitNavigationDuringTheHoldIsAUserTakeOver() = runTest {
        val hold = ThreadOpenGapHold(enabled = true, openedAtMs = 0L, nowMs = { testScheduler.currentTime })
        val signals = MutableStateFlow(ThreadOpenGapHoldSignal(standInStale = true, userScrolling = false, userNavigationCount = 3))
        val userOwned = startHold(hold, signals, userNavigationCountAtStart = 3)

        advanceTimeBy(50L)
        signals.value = signals.value.copy(userNavigationCount = 4)
        runCurrent()

        assertTrue(userOwned.await())
        assertEquals(ThreadOpenGapHoldEnd.User, hold.end)
    }

    @Test
    fun aPreviewStubPastTheStoredTailIsATailGap() {
        val stored = listOf("m1", "m2")
        val stub = message("p3", seq = null)
        val merged = listOf(message("m1", seq = 1), message("m2", seq = 2), stub)

        assertTrue(previewStubPastStoredTail(merged, previewSuppliedIds = setOf("p3"), canonicalMessageIds = stored))
        // The newest row is stored: no gap.
        assertFalse(
            previewStubPastStoredTail(merged.take(2), previewSuppliedIds = setOf("p3"), canonicalMessageIds = stored),
        )
        // A preview that a stored message backs is not a stub.
        assertFalse(previewStubPastStoredTail(merged, previewSuppliedIds = setOf("p3"), canonicalMessageIds = stored + "p3"))
        // Only stubs, nothing stored: the stubs are the whole copy, no gap is known.
        assertFalse(previewStubPastStoredTail(listOf(stub), previewSuppliedIds = setOf("p3"), canonicalMessageIds = emptyList()))
        assertFalse(previewStubPastStoredTail(emptyList(), previewSuppliedIds = emptySet(), canonicalMessageIds = stored))
    }

    private fun TestScope.startHold(
        hold: ThreadOpenGapHold,
        signals: MutableStateFlow<ThreadOpenGapHoldSignal>,
        userNavigationCountAtStart: Int = signals.value.userNavigationCount,
        standInStale: () -> Boolean = { true },
    ) = async {
        hold.holdInitialPositioning(
            slice = {
                val base = payload(message("m1", seq = 1)).copy(durableLastKnown = true)
                base.copy(durableTailGapKnown = standInStale()).toThreadTimelineSlice()
            },
            signals = signals,
            userNavigationCountAtStart = userNavigationCountAtStart,
        )
    }.also { runCurrent() }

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

    private fun message(id: String, seq: Long?): RaftThreadMessageItem =
        RaftThreadMessageItem(id = id, authorId = "u1", authorName = "Artin", body = "body $id", seq = seq)
}
