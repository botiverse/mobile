package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_CLOSE_REASON_WARM_DISPOSED
import build.raft.dictation.core.DictationClock
import build.raft.dictation.core.DictationReusablePool
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Memory-only lifecycle-bound manager for dictation v3 1-hour reusable WebSocket tokens and warm
 * streams (`#wg-live:#62`, `#wg-live:#63`, Tenny `msg=7a71977b`).
 *
 * Security & lifecycle invariants:
 * - Strictly in-memory: NEVER persists tokens to disk, preferences, or URLs; NEVER logs token strings.
 * - Immediately wipes ALL tokens & warm sockets on logout / account switch / 401 session clear
 *   ([clearAll]).
 * - Immediately evicts ALL server scopes for a user on any personal-dictionary mutation
 *   ([invalidateUser]), since personal dictionary `hot` terms are signed into the 1-hour token.
 * - Immediately evicts a server's scope on server leave/delete/removal or when
 *   `dictation_reusable_permit_v0` / `voice_dictation_v1` flips OFF ([invalidateServer]).
 * - Closes idle warm sockets on active-server switch or app background ([closeWarmStreams]) while
 *   keeping valid 1-hour tokens for joined servers in memory.
 */
@RaftCoreInternalApi
class VoiceDictationReusablePoolManager(
    val pool: DictationReusablePool = DictationReusablePool(),
) {
    private data class ScopeMeta(
        val serverId: String,
        val userId: String,
    )

    private val lock = SynchronizedObject()
    private val trackedScopes = LinkedHashMap<String, ScopeMeta>()

    /** Deterministic collision-free scope key for `(serverId, userId)`. */
    fun scopeKey(serverId: String, userId: String): String =
        buildVoiceDictationReusableScopeKey(serverId = serverId, userId = userId)

    /** Records `(serverId, userId)` for user/server-level invalidation and returns its scope key. */
    fun trackScope(serverId: String, userId: String): String? {
        val cleanServer = serverId.trim()
        val cleanUser = userId.trim()
        if (cleanServer.isEmpty() || cleanUser.isEmpty()) return null
        val key = buildVoiceDictationReusableScopeKey(cleanServer, cleanUser)
        synchronized(lock) {
            trackedScopes[key] = ScopeMeta(serverId = cleanServer, userId = cleanUser)
        }
        return key
    }

    /** Evicts every tracked scope belonging to [userId] (e.g. personal dictionary updated). */
    fun invalidateUser(
        userId: String?,
        reason: String = "dictionary_updated",
    ) {
        val cleanUser = userId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanUser == null) {
            clearAll(reason)
            return
        }
        val keysToEvict =
            synchronized(lock) {
                val matched = trackedScopes.entries.filter { it.value.userId == cleanUser }.map { it.key }
                matched.forEach(trackedScopes::remove)
                matched
            }
        keysToEvict.forEach { key -> pool.invalidateScope(key, reason) }
    }

    /** Evicts every tracked scope belonging to [serverId] (e.g. server left/deleted or flag disabled). */
    fun invalidateServer(
        serverId: String?,
        reason: String = "server_removed",
    ) {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val keysToEvict =
            synchronized(lock) {
                val matched = trackedScopes.entries.filter { it.value.serverId == cleanServer }.map { it.key }
                matched.forEach(trackedScopes::remove)
                matched
            }
        keysToEvict.forEach { key -> pool.invalidateScope(key, reason) }
    }

    /** Closes idle warm WebSockets across all scopes while keeping valid 1-hour tokens in memory. */
    fun closeWarmStreams(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        pool.closeWarmStreams(reason)
    }

    /** Wipes ALL cached tokens, cooldowns, in-flight mints, and warm WebSockets across every scope. */
    fun clearAll(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        synchronized(lock) {
            trackedScopes.clear()
        }
        pool.clearAll(reason)
    }
}

/** Deterministic collision-free scope key matching Web `buildVoiceDictationReusableScopeKey`. */
@RaftCoreInternalApi
fun buildVoiceDictationReusableScopeKey(serverId: String, userId: String): String {
    fun escape(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '%' -> append("%25")
                    ':' -> append("%3A")
                    else -> append(ch)
                }
            }
        }
    return "${escape(serverId.trim())}:${escape(userId.trim())}"
}

/** Process-wide memory-only dictation v3 reusable token & warm-stream registry. */
@RaftCoreInternalApi
object VoiceDictationReusablePoolRegistry {
    val process: VoiceDictationReusablePoolManager =
        VoiceDictationReusablePoolManager(
            pool =
                DictationReusablePool(
                    clock = DictationClock.System,
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                    allowInsecureLocalhost = false,
                ),
        )

    val pool: DictationReusablePool
        get() = process.pool

    fun trackScope(serverId: String, userId: String): String? = process.trackScope(serverId, userId)

    fun invalidateUser(userId: String?, reason: String = "dictionary_updated") {
        process.invalidateUser(userId, reason)
    }

    fun invalidateServer(serverId: String?, reason: String = "server_removed") {
        process.invalidateServer(serverId, reason)
    }

    fun closeWarmStreams(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        process.closeWarmStreams(reason)
    }

    fun clearAll(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        process.clearAll(reason)
    }
}
