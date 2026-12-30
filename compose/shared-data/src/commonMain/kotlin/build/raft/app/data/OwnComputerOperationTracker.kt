package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Tracks Computer restarts and upgrades initiated by THIS client so broadcast `computer:restart:done`
 * and `machine:upgrade-request` frames only bypass the 15 s + jitter `/machines` re-read limiter for
 * the initiating client (`#wg-mobile-sync:#642`, `#triage:#888`, web `slock#20321`
 * `ownComputerOperation.ts`).
 */
@RaftCoreInternalApi class OwnComputerOperationTracker(
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val restartStaleAfterMillis: Long = COMPUTER_RESTART_TIMEOUT_MILLIS + 30_000L,
) {
    private data class PendingRestart(
        val token: Long,
        var requestId: String?,
        val startedAtMs: Long,
    )

    private val lock = SynchronizedObject()
    private var nextRestartToken: Long = 0L
    private val pendingRestarts = mutableMapOf<Pair<String, String>, PendingRestart>()
    private val acceptedUpgradeIds = mutableMapOf<Pair<String, String>, String>()

    /** Marks a restart POST started by this client before the HTTP answer returns. */
    fun recordRestartStarted(serverId: String, machineId: String): Long {
        val key = operationKey(serverId, machineId) ?: return 0L
        return synchronized(lock) {
            val token = ++nextRestartToken
            pendingRestarts[key] = PendingRestart(token = token, requestId = null, startedAtMs = nowMillis())
            token
        }
    }

    /** Attaches the server's [requestId] to an already-started restart if not already settled. */
    fun recordRestartAccepted(serverId: String, machineId: String, token: Long, requestId: String?) {
        val key = operationKey(serverId, machineId) ?: return
        val cleanRequestId = requestId?.trim()?.takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            val entry = pendingRestarts[key] ?: return
            if (entry.token == token) {
                entry.requestId = cleanRequestId
            }
        }
    }

    /** Drops a pending restart when the POST failed or threw. */
    fun clearRestart(serverId: String, machineId: String, token: Long) {
        val key = operationKey(serverId, machineId) ?: return
        synchronized(lock) {
            if (pendingRestarts[key]?.token == token) {
                pendingRestarts.remove(key)
            }
        }
    }

    /**
     * Returns whether `computer:restart:done` for ([serverId], [machineId], [requestId]) finishes a
     * restart this client initiated, and clears the pending marker when it matches (or is stale).
     */
    fun consumeOwnRestart(serverId: String, machineId: String, requestId: String): Boolean {
        val key = operationKey(serverId, machineId) ?: return false
        val cleanRequestId = requestId.trim().takeIf { it.isNotBlank() } ?: return false
        val now = nowMillis()
        return synchronized(lock) {
            val entry = pendingRestarts[key] ?: return@synchronized false
            if (now - entry.startedAtMs > restartStaleAfterMillis) {
                pendingRestarts.remove(key)
                return@synchronized false
            }
            val matches = entry.requestId == null || entry.requestId == cleanRequestId
            if (matches) {
                pendingRestarts.remove(key)
            }
            matches
        }
    }

    /** Records an accepted Computer upgrade request id initiated by this client. */
    fun recordUpgradeAccepted(serverId: String, machineId: String, requestId: String) {
        val key = operationKey(serverId, machineId) ?: return
        val cleanRequestId = requestId.trim().takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            acceptedUpgradeIds[key] = cleanRequestId
        }
    }

    /**
     * True when [request] ends (`state != "pending"`) an upgrade this client initiated, or the
     * server's own automatic retry of it (`autoRetryOfRequestId`, web `applyUpgradeRequestPush`).
     */
    fun isOwnUpgradeSettled(
        serverId: String,
        machineId: String,
        request: SettingsComputerUpgradeRequestSnapshot?,
    ): Boolean {
        if (request == null || request.state == "pending") return false
        val key = operationKey(serverId, machineId) ?: return false
        val accepted = synchronized(lock) { acceptedUpgradeIds[key] } ?: return false
        val cleanId = request.id.trim()
        val cleanAutoRetryOf = request.autoRetryOfRequestId?.trim()?.takeIf { it.isNotBlank() }
        return accepted == cleanId || (cleanAutoRetryOf != null && accepted == cleanAutoRetryOf)
    }

    fun clearServer(serverId: String) {
        val cleanServer = serverId.trim().takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            pendingRestarts.keys.removeAll { it.first == cleanServer }
            acceptedUpgradeIds.keys.removeAll { it.first == cleanServer }
        }
    }

    fun clear() {
        synchronized(lock) {
            pendingRestarts.clear()
            acceptedUpgradeIds.clear()
        }
    }

    private fun operationKey(serverId: String, machineId: String): Pair<String, String>? {
        val cleanServer = serverId.trim().takeIf { it.isNotBlank() } ?: return null
        val cleanMachine = machineId.trim().takeIf { it.isNotBlank() } ?: return null
        return cleanServer to cleanMachine
    }
}

@RaftCoreInternalApi object ProcessOwnComputerOperations {
    val tracker: OwnComputerOperationTracker = OwnComputerOperationTracker()
}
