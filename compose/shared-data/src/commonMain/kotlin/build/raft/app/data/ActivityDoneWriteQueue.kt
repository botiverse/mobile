package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext

/** Done writes in flight per server (botiverse/slock #18914 `ACTIVITY_DONE_WRITES_IN_FLIGHT`). */
@RaftCoreInternalApi const val ActivityDoneWritesInFlight: Int = 3

/** How a write given to [ActivityDoneWriteQueue.send] ended. */
@RaftCoreInternalApi sealed interface ActivityDoneWriteOutcome<out T> {
    /** The write was sent; [result] is its answer. */
    data class Sent<T>(val result: T) : ActivityDoneWriteOutcome<T>

    /** Not sent: by its turn the signed-in person was no longer the one who pressed (slock #18915). */
    data object NotSentWriterChanged : ActivityDoneWriteOutcome<Nothing>
}

/**
 * Every Activity Done write (a conversation's, an object's and its undo, one on another server's
 * row, a frontier catch-up) goes through its server's queue (`#triage:#823`, botiverse/slock #18914
 * `queueActivityDoneWrite`): at most [inFlightCap] of that server's at once, sent in the order
 * pressed. On 12-11 one session pressed Done ~290 times in ~135 s; each write went out at once and,
 * once the database slowed, 115 were in flight and production stalled.
 *
 * The rows still leave the list at once; a row whose write waits here is held with no deadline
 * (the store's `awaitingSend` holds) until the write is sent, when its cap starts.
 *
 * Who pressed (slock #18915): [send]'s `mayStillSend` is asked when the write's turn comes and
 * before each `429 read_mutation_busy` resend ([ReadMutationResendGuard]); a write whose person
 * changed meanwhile (an account switch) is dropped unsent.
 */
@RaftCoreInternalApi class ActivityDoneWriteQueue(
    private val inFlightCap: Int = ActivityDoneWritesInFlight,
) {
    private class Lane {
        var inFlight = 0
        val waiting = ArrayDeque<CompletableDeferred<Unit>>()
    }

    private val lock = SynchronizedObject()
    private val lanes = mutableMapOf<String, Lane>()

    /** Writes of [serverId] in flight now (tests, diagnostics). */
    fun inFlight(serverId: String?): Int = synchronized(lock) { lanes[serverId.orEmpty()]?.inFlight ?: 0 }

    /** Writes of [serverId] waiting for a slot now (tests, diagnostics). */
    fun waiting(serverId: String?): Int = synchronized(lock) { lanes[serverId.orEmpty()]?.waiting?.size ?: 0 }

    /**
     * Runs [write] through [serverId]'s queue: now while fewer than [inFlightCap] of that server's
     * are in flight and none waits, else after the ones queued before it. When its turn comes,
     * [mayStillSend] decides: false drops it unsent ([ActivityDoneWriteOutcome.NotSentWriterChanged]);
     * true runs [onSend] (where a hold's cap starts) and then [write].
     */
    suspend fun <T> send(
        serverId: String?,
        mayStillSend: suspend () -> Boolean,
        onSend: () -> Unit = {},
        write: suspend () -> T,
    ): ActivityDoneWriteOutcome<T> {
        val key = serverId.orEmpty()
        acquire(key)
        try {
            if (!mayStillSend()) return ActivityDoneWriteOutcome.NotSentWriterChanged
            onSend()
            return ActivityDoneWriteOutcome.Sent(withContext(ReadMutationResendGuard(mayStillSend)) { write() })
        } finally {
            release(key)
        }
    }

    private suspend fun acquire(key: String) {
        val ticket =
            synchronized(lock) {
                val lane = lanes.getOrPut(key) { Lane() }
                if (lane.inFlight < inFlightCap && lane.waiting.isEmpty()) {
                    lane.inFlight += 1
                    null
                } else {
                    CompletableDeferred<Unit>().also { lane.waiting.addLast(it) }
                }
            } ?: return
        try {
            ticket.await()
        } catch (cancelled: CancellationException) {
            // Still waiting: leave the line. Already handed a slot: give it on.
            val stillWaiting = synchronized(lock) { lanes[key]?.waiting?.remove(ticket) == true }
            if (!stillWaiting) release(key)
            throw cancelled
        }
    }

    /** One write of [key] ended: its slot goes to the next waiting write, else is freed. */
    private fun release(key: String) {
        val next =
            synchronized(lock) {
                val lane = lanes[key]
                val handedOn = lane?.waiting?.removeFirstOrNull()
                if (lane != null && handedOn == null) {
                    lane.inFlight -= 1
                    if (lane.inFlight <= 0) lanes.remove(key)
                }
                handedOn
            }
        next?.complete(Unit)
    }
}
