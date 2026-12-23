package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Carried in the coroutine context of an automatic load (#proj-mobile:#743): [SharedRaftNetworkClient]
 * notes here every request of it that the server answered with a 429. The load's own result often no longer
 * says so (a focused open falls back to the latest page on any passing failure), and an automatic reader
 * must wait after one ([messageContextRateLimitWaitMillis]).
 */
@RaftCoreInternalApi class RaftRateLimitNote : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftRateLimitNote>

    private val lock = SynchronizedObject()
    private var limitedFlag = false
    private var longestRetryAfterMillis: Long? = null

    /** A request of the load was answered with a 429. */
    val limited: Boolean get() = synchronized(lock) { limitedFlag }

    /** The longest `Retry-After` of those answers, when one named it. */
    val retryAfterMillis: Long? get() = synchronized(lock) { longestRetryAfterMillis }

    fun noteAnswer(status: Int, retryAfterMillis: Long?) {
        if (status != 429) return
        synchronized(lock) {
            limitedFlag = true
            if (retryAfterMillis != null) {
                longestRetryAfterMillis = maxOf(longestRetryAfterMillis ?: 0L, retryAfterMillis)
            }
        }
    }
}
