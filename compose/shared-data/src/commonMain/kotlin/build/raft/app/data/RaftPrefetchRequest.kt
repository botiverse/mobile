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
 * background lane. A taken-over prefetch is the open's load: [abort] no longer touches it, until the open gives
 * it back ([releaseOpenTakeover], its join timed out): from then on it is a background prefetch again.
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
    private var takenOverFlag = false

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
     * Stops this prefetch: later requests inside it are refused before they are sent. A no-op once an open
     * took it over ([tryTakeOverForOpen]): its flight is that open's load now, and an app backgrounded for a
     * moment, a flag flip or another queue decision must not fail the open's reads.
     */
    fun abort() {
        synchronized(lock) { if (!takenOverFlag) abortedFlag = true }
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
     * The open that took this prefetch over stopped waiting for it (its join timed out, it fetches itself):
     * the detached flight is background work again. Its later reads and retries go out as Background with
     * the header, and [abort] (owner change, app backgrounded, the kill switch) stops them again.
     */
    fun releaseOpenTakeover() {
        synchronized(lock) { takenOverFlag = false }
    }

    /** True once an open took this prefetch over ([tryTakeOverForOpen]). */
    val takenOverByOpen: Boolean get() = synchronized(lock) { takenOverFlag }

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
            if (takenOverFlag) return null
            unsentCount += 1
            RaftPrefetchSendTicket(this, countsAsSent)
        }

    /**
     * An open wants this prefetch's answer. True (and every later request goes out at the open's priority)
     * only when no request of it waits unsent and it was not aborted; false: the open must fetch for itself.
     */
    fun tryTakeOverForOpen(): Boolean =
        synchronized(lock) {
            if (takenOverFlag) return true
            if (abortedFlag || unsentCount > 0) return false
            takenOverFlag = true
            true
        }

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

    /**
     * A caller asking at [priority] would take this read's answer. A Background one always may (nothing to
     * promote). A Foreground / Visible one promotes the read, unless the aborted prefetch already stopped it
     * ([closeForAbort]): false, and that caller sends its own request.
     */
    fun tryJoin(priority: RaftRequestPriority): Boolean {
        if (priority == RaftRequestPriority.Background) return true
        synchronized(lock) {
            if (closedToJoiners) return false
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

    internal fun noteAnsweredForOpen() {
        synchronized(lock) { answeredForOpenFlag = true }
    }

    /** True once an attempt of this read went out as an open's or a joiner's: its answer is not the prefetch's. */
    val answeredForOpen: Boolean get() = synchronized(lock) { answeredForOpenFlag }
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
