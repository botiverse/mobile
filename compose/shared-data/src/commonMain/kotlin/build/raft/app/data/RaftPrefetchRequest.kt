package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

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
 * as in flight until [awaitTracked] returns. [abort] (owner change, app backgrounded) makes every later
 * request of this prefetch fail before it is sent, so such work ends at its next request.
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

    /** Requests sent (or joined) inside this prefetch. */
    val sent: Int get() = synchronized(lock) { sentCount }

    /** Writes refused inside this prefetch; always 0 unless a code path tried to write. */
    val refusedWrites: Int get() = synchronized(lock) { refusedWriteCount }

    /** The worst HTTP status seen: a 429 over a 5xx over anything else; 0 = no answer; null = nothing sent. */
    val status: Int? get() = synchronized(lock) { worstStatus }

    /** The `Retry-After` of the [status] answer, when it named one. */
    val retryAfterMillis: Long? get() = synchronized(lock) { lastRetryAfterMillis }

    fun headers(): Map<String, String> = mapOf(RaftPrefetchHeader to tier.wireValue)

    /** True once [abort] ran: no further request of this prefetch is sent. */
    val aborted: Boolean get() = synchronized(lock) { abortedFlag }

    /** Stops this prefetch: later requests inside it are refused before they are sent. */
    fun abort() {
        synchronized(lock) { abortedFlag = true }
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

    fun noteRefusedWrite() {
        synchronized(lock) { refusedWriteCount += 1 }
    }

    fun noteAnswer(status: Int, retryAfterMillis: Long?) {
        synchronized(lock) {
            sentCount += 1
            val current = worstStatus
            if (current == null || raftPrefetchStatusRank(status) > raftPrefetchStatusRank(current)) {
                worstStatus = status
                lastRetryAfterMillis = retryAfterMillis
            }
        }
    }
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
