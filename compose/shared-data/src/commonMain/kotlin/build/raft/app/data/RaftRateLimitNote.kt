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
 * [onRateLimited] gets whether the wait holds on every server of the account ([isMessageContextRequest]: that
 * limit is counted per person), and the `Retry-After`.
 *
 * A part of the load that runs on another scope takes this element along (the reply thread access flight, the
 * parent message lookup).
 */
@RaftCoreInternalApi class RaftRateLimitNote(
    private val onRateLimited: (everyServer: Boolean, retryAfterMillis: Long?) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftRateLimitNote>

    /** The request to [path] (without the API base) was answered with [status]. */
    fun noteAnswer(path: String, status: Int, retryAfterMillis: Long?) {
        if (status == 429) onRateLimited(isMessageContextRequest(path), retryAfterMillis)
    }
}

/**
 * #proj-mobile:#743: until when an account loads nothing ahead of a tap, because a server answered one of
 * those loads with a 429. The one place this is kept: the loads write it as the answer arrives
 * ([RaftRateLimitNote]), the Activity store, the Sync Core prefetch and the loads themselves read it before
 * they start.
 *
 * `GET /messages/context/:id` is counted per person across all servers (slock #19825), so its 429 holds the
 * account on every server of that environment; any other 429 holds it on the server that answered. Another
 * account, or the same one on another environment (its API base), is not held back.
 */
@RaftCoreInternalApi class PrewarmRateLimitPause(
    private val nowMillis: () -> Long = activityMonotonicClock(),
) {
    /** [serverId] null: every server of the account on that environment. */
    private data class Owner(val accountId: String, val environmentId: String, val serverId: String?)

    private val lock = SynchronizedObject()
    private val pausedUntil = mutableMapOf<Owner, Long>()

    /**
     * A load was answered with a 429 naming [retryAfterMillis]; returns the wait it asks for. A null [serverId]
     * holds every server. Of several 429s the latest end counts.
     */
    fun noteRateLimited(accountId: String, environmentId: String, serverId: String?, retryAfterMillis: Long?): Long {
        val wait = messageContextRateLimitWaitMillis(retryAfterMillis)
        synchronized(lock) {
            val now = nowMillis()
            pausedUntil.entries.removeAll { (_, until) -> until <= now }
            val owner = Owner(accountId, environmentId.normalizedEnvironmentId(), serverId)
            pausedUntil[owner] = maxOf(pausedUntil[owner] ?: Long.MIN_VALUE, now + wait)
        }
        return wait
    }

    /**
     * How long loads of [accountId] on [serverId] still wait; 0 when they may start. A null [serverId] asks only
     * for the wait that holds every server.
     */
    fun remainingMillis(accountId: String, environmentId: String, serverId: String?): Long =
        synchronized(lock) {
            val everyServer = Owner(accountId, environmentId.normalizedEnvironmentId(), serverId = null)
            val until =
                listOfNotNull(pausedUntil[everyServer], pausedUntil[everyServer.copy(serverId = serverId)]).maxOrNull()
                    ?: return@synchronized 0L
            (until - nowMillis()).coerceAtLeast(0L)
        }

    /** The account signed out or was switched. */
    fun clear() {
        synchronized(lock) { pausedUntil.clear() }
    }
}
