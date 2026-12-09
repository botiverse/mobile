package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftRequestQueueListener

/**
 * Single flight for identical GETs (feedback fb-52cc0499: Home, Activity and the thread page asked for
 * the same `channels/<id>`, `channels`, `channels/unread`, `servers/unread-summary` within a few
 * hundred ms of each other, each as its own request).
 *
 * A GET whose [Key] matches one that started at most [joinWindowMillis] ago and has not answered yet
 * waits for that request's answer instead of sending its own. The priority is not part of the key:
 * a Foreground ask joins a Visible or Background request already on the wire (once sent there is
 * nothing left to raise).
 *
 * The window is short on purpose: an ask is usually made because something changed, and a request sent
 * well before that change may answer without it. Only requests started together are shared.
 *
 * The one place priority matters is the scheduler's reconnect burst cap (#proj-mobile:#504): a
 * Background GET may wait for a slot before it is sent. Such a GET is joined only by another
 * Background ask (any time while queued; its window starts when it leaves for the wire). A
 * Foreground or Visible ask never joins a Background GET that has not been sent: it sends its own,
 * which later asks join, so opening a conversation after a reconnect never waits behind the cap. The
 * same holds while a primary-unavailable retry of a Background GET waits for its slot again. A
 * Foreground or Visible ask that joins a background prefetch's GET once it is on the wire promotes it
 * ([RaftPrefetchSharedRead.tryJoin]): its retry goes out at that ask's priority.
 *
 * Write barrier: a write (any non-GET) of the same account on the same environment, started or
 * finished after a GET was sent, closes that GET to joiners. A read acked mid-flight followed by a
 * reconcile of `channels/unread` must not take the counts read before the read ([noteWrite]).
 *
 * Cancellation: the request runs in the coroutine of the caller that sent it. If that caller is
 * cancelled, the callers waiting on it do not inherit the cancellation; the first of them sends the
 * request again. A waiter's own cancellation only cancels its wait.
 */
@RaftCoreInternalApi class RaftInFlightGetDedupe(
    private val joinWindowMillis: Long = RaftInFlightGetJoinWindowMillis,
    private val nowMillis: () -> Long = monotonicMillisClock(),
) {
    /** Writes of one account on one environment order the GETs of that account there. */
    data class WriteScope(val baseUrl: String, val sessionUserId: String?)

    data class Key(
        val baseUrl: String,
        val path: String,
        val query: List<Pair<String, String>>,
        val serverIdOverride: String?,
        val headers: List<Pair<String, String>>,
        val authority: Any?,
        /** Whose request it is when the server comes from the session (no override). */
        val sessionUserId: String?,
        val sessionServerId: String?,
    ) {
        val writeScope: WriteScope get() = WriteScope(baseUrl, sessionUserId)
    }

    private class Flight(
        var startedAtMillis: Long,
        val writeSequence: Long,
        val priority: RaftRequestPriority,
        /** The sender's read when it is a background prefetch's (#proj-mobile:#604). */
        val prefetchRead: RaftPrefetchSharedRead?,
    ) {
        val answer = CompletableDeferred<HomeNetworkResponse>()
        /** Waiting in the scheduler's Background queue: not sent yet, so any identical ask may join. */
        var queued: Boolean = false
        var sentNoted: Boolean = false
        /** A primary-unavailable retry of it waits in the scheduler's Background queue again. */
        var retryQueued: Boolean = false

        /**
         * A Background GET the scheduler has not let out yet (queued, or not yet admitted, or its retry queued in
         * the Background lane). A prefetch read's retry promoted for a joiner or an open (#proj-mobile:#604) is
         * queued at that priority, not Background: a later Foreground / Visible ask joins it.
         */
        val unsentBackground: Boolean
            get() =
                priority == RaftRequestPriority.Background &&
                    (!sentNoted || (retryQueued && prefetchRead?.backgroundRetryPending != false))
    }

    /** The sender went away before an answer; a waiter sends the request itself. */
    private class SenderGone : CancellationException("in-flight GET sender cancelled")

    private val lock = SynchronizedObject()
    private val flights = mutableMapOf<Key, Flight>()
    private val writeSequences = mutableMapOf<WriteScope, Long>()

    /** A write of [scope] starts or ends: GETs of [scope] already sent can no longer be joined. */
    fun noteWrite(scope: WriteScope) {
        synchronized(lock) { writeSequences[scope] = (writeSequences[scope] ?: 0L) + 1L }
    }

    /** Runs the write [send], closing the GETs of [scope] sent before it, both when it starts and ends. */
    suspend fun <T> write(scope: WriteScope, send: suspend () -> T): T {
        noteWrite(scope)
        try {
            return send()
        } finally {
            noteWrite(scope)
        }
    }

    private fun queueListener(flight: Flight): RaftRequestQueueListener =
        RaftRequestQueueListener(
            onQueued = {
                synchronized(lock) {
                    if (!flight.sentNoted) flight.queued = true else flight.retryQueued = true
                }
            },
            onSent = {
                synchronized(lock) {
                    flight.retryQueued = false
                    if (!flight.sentNoted) {
                        flight.sentNoted = true
                        if (flight.queued) {
                            flight.queued = false
                            flight.startedAtMillis = nowMillis()
                        }
                    }
                }
            },
        )

    /** GETs sent / GETs that took another request's answer, for tests and diagnostics. */
    var sent: Long = 0L
        private set
    var joined: Long = 0L
        private set

    /** Runs [send] for [key], asked at [priority] (the caller's). */
    suspend fun run(
        key: Key,
        priority: RaftRequestPriority = RaftRequestPriority.Visible,
        send: suspend () -> HomeNetworkResponse,
    ): HomeNetworkResponse {
        val prefetchRead = currentCoroutineContext()[RaftPrefetchSharedRead]
        while (true) {
            val now = nowMillis()
            var mine: Flight? = null
            val joinedFlight =
                synchronized(lock) {
                    val writeSequence = writeSequences[key.writeScope] ?: 0L
                    val existing = flights[key]
                    if (
                        existing != null &&
                        !existing.answer.isCompleted &&
                        (priority == RaftRequestPriority.Background || !existing.unsentBackground) &&
                        (existing.queued || now - existing.startedAtMillis <= joinWindowMillis) &&
                        existing.writeSequence == writeSequence &&
                        // Last: a Foreground / Visible joiner promotes a prefetch's read (its retry is theirs).
                        existing.prefetchRead?.tryJoin(priority) != false
                    ) {
                        joined += 1
                        existing
                    } else {
                        // May replace an unsent Background [existing]; it still answers its own waiters.
                        Flight(now, writeSequence, priority, prefetchRead).also { flight ->
                            flights[key] = flight
                            mine = flight
                            sent += 1
                        }
                        null
                    }
                }
            if (joinedFlight != null) {
                try {
                    return joinedFlight.answer.await()
                } catch (cancellation: CancellationException) {
                    // This waiter's own cancellation rethrows here; otherwise the sender went away.
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            val flight = mine ?: continue
            try {
                val response = withContext(queueListener(flight)) { send() }
                flight.answer.complete(response)
                return response
            } catch (cancellation: CancellationException) {
                flight.answer.completeExceptionally(SenderGone())
                throw cancellation
            } catch (error: Throwable) {
                flight.answer.completeExceptionally(error)
                throw error
            } finally {
                synchronized(lock) {
                    if (flights[key] === flight) flights.remove(key)
                }
            }
        }
    }
}

/** See [RaftInFlightGetDedupe]: how long after it was sent a GET can still be joined. */
@RaftCoreInternalApi const val RaftInFlightGetJoinWindowMillis: Long = 500L

private fun monotonicMillisClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
