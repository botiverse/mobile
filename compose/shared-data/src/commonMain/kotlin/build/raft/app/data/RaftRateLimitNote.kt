package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Carried in the coroutine context of an automatic load (#proj-mobile:#743): [SharedRaftNetworkClient] tells
 * it at once of every request of that load the server answered with a 429. The load's own result often does
 * not say so (a focused open falls back to the latest page, a missing header detail is left out), and whoever
 * asked for the load may be gone by then.
 *
 * A part of the load that runs on another scope takes this element along (the reply thread access flight, the
 * parent message lookup).
 */
@RaftCoreInternalApi class RaftRateLimitNote(
    private val onRateLimited: (retryAfterMillis: Long?) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftRateLimitNote>

    fun noteAnswer(status: Int, retryAfterMillis: Long?) {
        if (status == 429) onRateLimited(retryAfterMillis)
    }
}

/**
 * #proj-mobile:#743: until when an account loads nothing ahead of a tap on a server, because that server
 * answered one of those loads with a 429. The one place this is kept: the loads write it as the answer
 * arrives ([RaftRateLimitNote]), the Activity store and the loads themselves read it before they start.
 * The server counts per person, so another account or another server is not held back.
 */
@RaftCoreInternalApi class PrewarmRateLimitPause(
    private val nowMillis: () -> Long = activityMonotonicClock(),
) {
    private data class Owner(val accountId: String, val serverId: String)

    private val lock = SynchronizedObject()
    private val pausedUntil = mutableMapOf<Owner, Long>()

    /** A load was answered with a 429 naming [retryAfterMillis]; returns the wait it asks for. */
    fun noteRateLimited(accountId: String, serverId: String, retryAfterMillis: Long?): Long {
        val wait = messageContextRateLimitWaitMillis(retryAfterMillis)
        synchronized(lock) {
            val now = nowMillis()
            pausedUntil.entries.removeAll { (_, until) -> until <= now }
            val owner = Owner(accountId, serverId)
            pausedUntil[owner] = maxOf(pausedUntil[owner] ?: Long.MIN_VALUE, now + wait)
        }
        return wait
    }

    /** How long loads of [accountId] on [serverId] still wait; 0 when they may start. */
    fun remainingMillis(accountId: String, serverId: String): Long =
        synchronized(lock) {
            val until = pausedUntil[Owner(accountId, serverId)] ?: return@synchronized 0L
            (until - nowMillis()).coerceAtLeast(0L)
        }

    /** The account signed out or was switched. */
    fun clear() {
        synchronized(lock) { pausedUntil.clear() }
    }
}
