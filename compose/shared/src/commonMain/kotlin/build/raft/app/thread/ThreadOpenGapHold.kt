package build.raft.app.thread

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The longest the initial positioning waits for the network page, from the open (#proj-mobile:#601). */
internal const val ThreadOpenGapHoldBoundMs = 400L

/** How a gap hold ended (`gap_hold_end` in the open trace). */
internal object ThreadOpenGapHoldEnd {
    /** The network page replaced the stale stand-in within the bound. */
    const val Network = "network"

    /** The bound passed first: the stand-in is positioned as today (following the latest). */
    const val Timeout = "timeout"

    /** The user scrolled or navigated during the hold: the list stays where they took it. */
    const val User = "user"
}

/** What the hold watches while it waits (read from the list's snapshot state in production). */
internal data class ThreadOpenGapHoldSignal(
    /** The frame shown is still the stale durable stand-in ([isStaleStandIn]). */
    val standInStale: Boolean,
    /** A scroll the list did not issue itself is in progress (a drag or its fling). */
    val userScrolling: Boolean,
    /** [ThreadListViewport.userNavigationCount] now. */
    val userNavigationCount: Int,
)

/**
 * The thread open gap hold (#proj-mobile:#601, flag `mobile_thread_open_gap_hold_v0`).
 *
 * When the durable stand-in is known to miss newer messages below its newest row
 * ([ThreadTimelineSlice.durableTailGapKnown]), positioning it as the latest and then letting the
 * network page push it away is the jump. The list still draws the stand-in from the first frame (a
 * reversed list rests on its end without any scroll: never blank, never a Loading frame), but the
 * initial bottom anchor, which declares the list positioned and following the latest, waits:
 * - until the network page replaces the stand-in, then it positions on the real latest;
 * - or until [ThreadOpenGapHoldBoundMs] after the open (the page's push slide, so a page that lands
 *   during the slide adds no latency). Then the stand-in is positioned as today, following the
 *   latest: a "latest" open must land on the latest, so a page that lands later still pushes the
 *   stand-in (Lagoon, #proj-mobile:#601). `gap_hold_end=timeout` counts those opens.
 *
 * One per list instance. Read and written from composition / the list's effects (main thread) only.
 */
internal class ThreadOpenGapHold(
    private val enabled: Boolean,
    private val openedAtMs: Long,
    private val nowMs: () -> Long = ThreadOpenClock::nowMs,
) {
    private var holdStartMs = -1L

    /** Null until a hold ended: [ThreadOpenGapHoldEnd]. */
    var end: String? = null
        private set

    /** How long the initial positioning waited (0 when it never did). */
    var heldMs: Long = 0L
        private set

    /** The stand-in was known to miss newer messages in some frame (whether or not the flag holds). */
    var sawTailGap: Boolean = false
        private set

    val timedOut: Boolean
        get() = end == ThreadOpenGapHoldEnd.Timeout

    /**
     * Milliseconds the initial positioning of [slice] should still wait; 0 = position now. Ends the
     * hold (records [end] and [heldMs]) the first time it answers 0 after holding.
     */
    fun remainingMs(slice: ThreadTimelineSlice): Long {
        val gap = slice.isStaleStandIn()
        if (gap) sawTailGap = true
        if (end != null || !enabled) return 0L
        val now = nowMs()
        if (!gap) {
            if (holdStartMs >= 0) finish(ThreadOpenGapHoldEnd.Network, now)
            return 0L
        }
        if (holdStartMs < 0) holdStartMs = now
        val remaining = openedAtMs + ThreadOpenGapHoldBoundMs - now
        if (remaining <= 0L) {
            finish(ThreadOpenGapHoldEnd.Timeout, now)
            return 0L
        }
        return remaining
    }

    /**
     * Waits while the initial positioning of the current frame is held: until the stand-in is replaced,
     * the bound passes, or the user takes over the viewport (a drag / fling, or an explicit navigation
     * counted from [userNavigationCountAtStart]). Returns true when the user took over: the caller must
     * not position the list (it stays where the user took it, as a drag before the hold does).
     */
    suspend fun holdInitialPositioning(
        slice: () -> ThreadTimelineSlice,
        signals: Flow<ThreadOpenGapHoldSignal>,
        userNavigationCountAtStart: Int,
        log: (String) -> Unit = {},
    ): Boolean {
        val remaining = remainingMs(slice())
        if (remaining <= 0L) return false
        log("thread_open_gap_hold action=hold remainingMs=$remaining")
        var userTookOver = false
        withTimeoutOrNull(remaining) {
            signals.first { signal ->
                if (signal.userScrolling || signal.userNavigationCount != userNavigationCountAtStart) {
                    userTookOver = true
                }
                userTookOver || !signal.standInStale
            }
        }
        if (userTookOver) {
            if (end == null) finish(ThreadOpenGapHoldEnd.User, nowMs())
        } else {
            remainingMs(slice())
        }
        log("thread_open_gap_hold action=end end=$end heldMs=$heldMs")
        return userTookOver
    }

    private fun finish(reason: String, now: Long) {
        end = reason
        heldMs = (now - holdStartMs).coerceAtLeast(0L)
    }
}

/** The durable stand-in, known to miss newer messages below its newest row. */
internal fun ThreadTimelineSlice.isStaleStandIn(): Boolean = durableLastKnown && durableTailGapKnown && messages.isNotEmpty()
