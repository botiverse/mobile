package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.RaftRequestPriority

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Job

/**
 * `X-Raft-Prefetch` (#proj-mobile:#604, RFC v2 §3.2; server botiverse/slock #18349): marks a silent
 * background prefetch so the server records `prefetch=true` / `prefetch_tier` on its trace and can
 * throttle or `429` prefetch traffic on its own. A bounded enum ([RaftPrefetchTier]).
 */
@RaftCoreInternalApi const val RaftPrefetchHeader = "X-Raft-Prefetch"

/** The [RaftPrefetchHeader] values. Phase 1 sends only [P1]. */
@RaftCoreInternalApi enum class RaftPrefetchTier(val wireValue: String) {
    /** The open channel's viewport: its task conversations and reply threads. */
    P1("p1"),
    /** Home / Activity lists (Phase 2). */
    P2("p2"),
    /** Speculative fill (Phase 3). */
    P3("p3"),
}

/**
 * The coroutine context of one prefetch ([SyncCoreBackgroundPrefetchQueue]), as [InboxFetchReasonContext]
 * carries its header: every request [SharedRaftNetworkClient] sends inside it
 *
 * - carries `X-Raft-Prefetch: <tier>`;
 * - goes out at [DataRequestPriority.Background], whatever its caller asked for (the open's own fetch
 *   path is reused, and it asks Foreground);
 * - must be a read: a write (any method but GET, or a body) is refused before it is sent and counted in
 *   [refusedWrites]. A prefetch never creates a thread, follows, marks read or changes anything else on
 *   the server (Tenny's rule 1, "zero seen side effects").
 *
 * It also notes what came back, so the queue can honour a `429`'s `Retry-After` and back off on `5xx`:
 * the worst answer of the prefetch ([status], [retryAfterMillis]).
 *
 * Part of a prefetch can run outside the queue's coroutine (the payload store's prewarm slot runs the
 * fetch on its own scope): that work registers itself with [track], and the queue counts the prefetch
 * as in flight until [awaitTracked] returns. [abort] (owner change, app backgrounded, flag off) makes every
 * later request of this prefetch fail before it is sent, so such work ends at its next request.
 *
 * An open may take the prefetch over ([tryTakeOverForOpen]) only while none of its requests waits unsent
 * (a Background read the scheduler still holds, e.g. behind the reconnect burst cap, or a read joined to a
 * flight that has not answered, a primary-unavailable retry included) and it was not aborted: from then on
 * its requests go out at the open's priority, without the header, so the open never waits behind the
 * background lane. A taken-over prefetch is the open's load: [abort] no longer touches it (it is remembered),
 * until every open that took it over gives it back ([releaseOpenTakeover]: its join timed out, its flight was
 * cancelled, the open itself went away): from then on it is a background prefetch again, and a remembered
 * abort applies. Several opens can hold one prefetch at once (each [tryTakeOverForOpen] that returned true
 * is one hold); only the last release demotes it.
 */
@RaftCoreInternalApi class RaftPrefetchRequestContext(val tier: RaftPrefetchTier) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftPrefetchRequestContext>

    private val lock = SynchronizedObject()
    private var sentCount = 0
    private var refusedWriteCount = 0
    private var worstStatus: Int? = null
    private var lastRetryAfterMillis: Long? = null
    private var abortedFlag = false
    private var trackedJobs: List<Job> = emptyList()
    private var unsentCount = 0
    /** Opens holding this prefetch ([tryTakeOverForOpen] true, not yet [releaseOpenTakeover]d). */
    private var openHolds = 0
    /** [abort] was asked while an open held the prefetch: it applies once the last hold is released. */
    private var abortRequestedFlag = false

    /**
     * Requests this prefetch put on the wire itself (a read joined to another flight or answered from cache is
     * not one; a primary-unavailable retry of a read counts once with it; reads after a takeover are the
     * open's and not counted).
     */
    val sent: Int get() = synchronized(lock) { sentCount }

    /** Writes refused inside this prefetch; always 0 unless a code path tried to write. */
    val refusedWrites: Int get() = synchronized(lock) { refusedWriteCount }

    /** The worst HTTP status seen: a 429 over a 5xx over anything else; 0 = no answer; null = nothing sent. */
    val status: Int? get() = synchronized(lock) { worstStatus }

    /** The `Retry-After` of the [status] answer, when it named one. */
    val retryAfterMillis: Long? get() = synchronized(lock) { lastRetryAfterMillis }

    fun headers(): Map<String, String> = mapOf(RaftPrefetchHeader to tier.wireValue)

    /** True once [abort] ran (before any takeover): no further request of this prefetch is sent. */
    val aborted: Boolean get() = synchronized(lock) { abortedFlag }

    /**
     * Stops this prefetch: later requests inside it are refused before they are sent. Deferred while an open
     * holds it ([tryTakeOverForOpen]): its flight is that open's load now, and an app backgrounded for a
     * moment, a flag flip or another queue decision must not fail the open's reads. The abort is remembered
     * and applies when the last open gives the prefetch back ([releaseOpenTakeover]).
     */
    fun abort() {
        synchronized(lock) { if (openHolds > 0) abortRequestedFlag = true else abortedFlag = true }
    }

    /** [job] does part of this prefetch outside the queue's own coroutine; see [awaitTracked]. */
    fun track(job: Job?) {
        job ?: return
        synchronized(lock) { trackedJobs = trackedJobs.filter { it.isActive } + job }
    }

    /** Waits until every [track]ed job has ended. */
    suspend fun awaitTracked() {
        while (true) {
            val active = synchronized(lock) { trackedJobs.filter { it.isActive } }
            if (active.isEmpty()) return
            active.forEach { it.join() }
        }
    }

    /**
     * One open that took this prefetch over stopped waiting for it (its join timed out, the flight was cancelled
     * or aborted under it, the open itself was cancelled): it gives back its hold. When that was the last hold,
     * the detached flight is background work again: its later reads and retries go out as Background with the
     * header, an [abort] asked meanwhile applies now, and a later [abort] (owner change, app backgrounded, the
     * kill switch) stops them again. Each true [tryTakeOverForOpen] is released at most once by its caller.
     */
    fun releaseOpenTakeover() {
        synchronized(lock) {
            if (openHolds == 0) return
            openHolds -= 1
            if (openHolds == 0 && abortRequestedFlag) {
                abortRequestedFlag = false
                abortedFlag = true
            }
        }
    }

    /** True while at least one open holds this prefetch ([tryTakeOverForOpen]). */
    val takenOverByOpen: Boolean get() = synchronized(lock) { openHolds > 0 }

    /** Opens holding this prefetch now. */
    val openTakeoverHolds: Int get() = synchronized(lock) { openHolds }

    /** Requests of this prefetch started but not yet let out by the scheduler (or not yet answered, when joined). */
    val unsentRequests: Int get() = synchronized(lock) { unsentCount }

    /**
     * A request of this prefetch starts. Null once an open took it over (the request goes out as the open's);
     * otherwise a ticket that stays "unsent" until [RaftPrefetchSendTicket.markSent] or [RaftPrefetchSendTicket.close].
     */
    fun beginRequest(): RaftPrefetchSendTicket? = begin(countsAsSent = true)

    /**
     * A primary-unavailable retry of a read already counted in [sent] is about to wait for the scheduler
     * again. Like [beginRequest] (null once taken over: the retry goes out as the open's), but its
     * [RaftPrefetchSendTicket.markSent] does not count a second request.
     */
    fun beginRetry(): RaftPrefetchSendTicket? = begin(countsAsSent = false)

    private fun begin(countsAsSent: Boolean): RaftPrefetchSendTicket? =
        synchronized(lock) {
            if (openHolds > 0) return null
            unsentCount += 1
            RaftPrefetchSendTicket(this, countsAsSent)
        }

    /**
     * An open wants this prefetch's answer. True (and every later request goes out at the open's priority)
     * when another open already holds it, or when no request of it waits unsent and it was not aborted; false:
     * the open must fetch for itself. A true answer is one hold: the caller gives it back with
     * [releaseOpenTakeover] when it stops waiting for the prefetch without its answer.
     */
    fun tryTakeOverForOpen(): Boolean =
        synchronized(lock) {
            if (openHolds > 0) {
                openHolds += 1
                return true
            }
            if (abortedFlag || unsentCount > 0) return false
            openHolds = 1
            true
        }

    /** What [tryTakeOverForOpen] would answer now, without taking a hold. */
    fun canTakeOverForOpen(): Boolean =
        synchronized(lock) { openHolds > 0 || (!abortedFlag && unsentCount == 0) }

    internal fun ticketSent(ticket: RaftPrefetchSendTicket) {
        synchronized(lock) {
            if (ticket.settled) return
            ticket.settled = true
            unsentCount -= 1
            if (ticket.countsAsSent) sentCount += 1
        }
    }

    internal fun ticketClosed(ticket: RaftPrefetchSendTicket) {
        synchronized(lock) {
            if (ticket.settled) return
            ticket.settled = true
            unsentCount -= 1
        }
    }

    fun noteRefusedWrite() {
        synchronized(lock) { refusedWriteCount += 1 }
    }

    fun noteAnswer(status: Int, retryAfterMillis: Long?) {
        synchronized(lock) {
            val current = worstStatus
            if (current == null || raftPrefetchStatusRank(status) > raftPrefetchStatusRank(current)) {
                worstStatus = status
                lastRetryAfterMillis = retryAfterMillis
            }
        }
    }
}

/**
 * One request of a [RaftPrefetchRequestContext], carried in the request's coroutine context. The network
 * client marks it [markSent] when the scheduler lets it out on this prefetch's own coroutine (so a read
 * joined to another flight, or answered from a cache, is never counted as sent), and [close]s it when the
 * request returns.
 */
@RaftCoreInternalApi class RaftPrefetchSendTicket internal constructor(
    private val owner: RaftPrefetchRequestContext,
    /** False for a retry's ticket ([RaftPrefetchRequestContext.beginRetry]): the read was counted once already. */
    internal val countsAsSent: Boolean = true,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftPrefetchSendTicket>

    /** Guarded by the owner's lock. */
    internal var settled: Boolean = false

    fun markSent() = owner.ticketSent(this)

    fun close() = owner.ticketClosed(this)
}

/**
 * One read of a [RaftPrefetchRequestContext] as the in-flight GET sharing ([RaftInFlightGetDedupe],
 * [RaftChannelDetailGetCoalescer]) sees it. The prefetch header is an observability header, so an identical
 * open read can join the prefetch's request once its attempt is on the wire. A Foreground or Visible caller
 * that joins it ([tryJoin]) promotes the shared request: a primary-unavailable retry then goes out at that
 * caller's priority without the header (never behind the background lane), and an abort of the prefetch no
 * longer ends the read with the raw answer: it is retried for the joiner like any of its own reads.
 */
@RaftCoreInternalApi class RaftPrefetchSharedRead(
    /** The priority and headers the read was asked with (an open's, once it took the prefetch over). */
    internal val openPriority: DataRequestPriority,
    internal val openHeaders: Map<String, String>,
    /** The headers of the read as the prefetch's own (with [RaftPrefetchHeader]). */
    internal val prefetchHeaders: Map<String, String>,
    /** True when the read went out as an open's from its first attempt (the prefetch was taken over). */
    answeredForOpenAtStart: Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftPrefetchSharedRead>

    private val lock = SynchronizedObject()
    private var joinedPriority: RaftRequestPriority? = null
    private var closedToJoiners = false
    private var answeredForOpenFlag = answeredForOpenAtStart
    private var backgroundRetryPendingFlag = false

    /**
     * A caller asking at [priority] would take this read's answer. A Background one always may (nothing to
     * promote). A Foreground / Visible one promotes the read, unless the aborted prefetch already stopped it
     * ([closeForAbort]) or a Background retry of it was already decided and has not left yet
     * ([backgroundRetryPending]): false, and that caller sends its own request.
     */
    fun tryJoin(priority: RaftRequestPriority): Boolean {
        if (priority == RaftRequestPriority.Background) return true
        synchronized(lock) {
            if (closedToJoiners || backgroundRetryPendingFlag) return false
            val current = joinedPriority
            if (current == null || priority.ordinal < current.ordinal) joinedPriority = priority
            return true
        }
    }

    /** The highest priority a Foreground / Visible joiner asked at; null while none joined. */
    val joinedForegroundPriority: RaftRequestPriority? get() = synchronized(lock) { joinedPriority }

    /**
     * The prefetch was aborted: true (stop; no Foreground / Visible caller may join from now on) unless one
     * already joined, then false: the read is that caller's and goes on.
     */
    fun closeForAbort(): Boolean =
        synchronized(lock) {
            if (joinedPriority != null) return false
            closedToJoiners = true
            true
        }

    /**
     * A primary-unavailable retry of this read is decided, atomically with [tryJoin]: a Foreground / Visible
     * joiner already there makes it [RaftPrefetchRetryRoute.Joined] (at that joiner's priority). Otherwise
     * [beginBackground] (the prefetch's [RaftPrefetchRequestContext.beginRetry]) is asked: a ticket makes it a
     * Background retry and, until it leaves ([noteSent]), no Foreground / Visible caller may join (each sends
     * its own instead of waiting behind the background lane); no ticket (an open holds the prefetch) makes it
     * the open's read.
     */
    fun decideRetry(beginBackground: () -> RaftPrefetchSendTicket?): RaftPrefetchRetryRoute =
        synchronized(lock) {
            val joined = joinedPriority
            if (joined != null) return RaftPrefetchRetryRoute.Joined(joined)
            val ticket = beginBackground() ?: return RaftPrefetchRetryRoute.Open
            backgroundRetryPendingFlag = true
            RaftPrefetchRetryRoute.Background(ticket)
        }

    /** An attempt of this read left for the wire: a decided Background retry no longer waits. */
    fun noteSent() {
        synchronized(lock) { backgroundRetryPendingFlag = false }
    }

    /**
     * True from a Background retry's decision ([decideRetry]) until it leaves: an in-flight sharing's view of
     * whether the retry it sees queued waits in the background lane (false: it was promoted, and a
     * Foreground / Visible ask may join it).
     */
    val backgroundRetryPending: Boolean get() = synchronized(lock) { backgroundRetryPendingFlag }

    internal fun noteAnsweredForOpen() {
        synchronized(lock) { answeredForOpenFlag = true }
    }

    /** True once an attempt of this read went out as an open's or a joiner's: its answer is not the prefetch's. */
    val answeredForOpen: Boolean get() = synchronized(lock) { answeredForOpenFlag }
}

/** How [RaftPrefetchSharedRead.decideRetry] sends a primary-unavailable retry. */
@RaftCoreInternalApi sealed interface RaftPrefetchRetryRoute {
    /** At the priority of the Foreground / Visible caller that joined the read. */
    class Joined(val priority: RaftRequestPriority) : RaftPrefetchRetryRoute
    /** As the prefetch's own Background read, waiting for the scheduler under [ticket]. */
    class Background(val ticket: RaftPrefetchSendTicket) : RaftPrefetchRetryRoute
    /** As the read of the open that holds the prefetch. */
    object Open : RaftPrefetchRetryRoute
}

/** 429 outranks 5xx, which outranks no answer, which outranks everything else. */
private fun raftPrefetchStatusRank(status: Int): Int =
    when {
        status == 429 -> 3
        status >= 500 -> 2
        status == 0 -> 1
        else -> 0
    }

/** True for what a prefetch may send: a GET without a body. */
@RaftCoreInternalApi fun raftPrefetchMaySend(method: String, bodyText: String?): Boolean =
    method.equals("GET", ignoreCase = true) && bodyText == null

/** The status [SharedRaftNetworkClient] answers a refused prefetch write with (never sent; no HTTP code). */
@RaftCoreInternalApi const val RaftPrefetchWriteRefusedCode = 0

@RaftCoreInternalApi const val RaftPrefetchWriteRefusedBody = """{"code":"prefetch_write_refused"}"""

/** The body of a request refused because its prefetch was aborted ([RaftPrefetchRequestContext.abort]). */
@RaftCoreInternalApi const val RaftPrefetchAbortedBody = """{"code":"prefetch_aborted"}"""
