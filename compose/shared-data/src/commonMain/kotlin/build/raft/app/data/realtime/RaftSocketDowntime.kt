package build.raft.app.data.realtime

import build.raft.app.data.defaultNowMillis
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Safety valve for the reconnect admission gate (`botiverse/slock#18100`, `#wg-mobile-sync:#439`).
 *
 * While a server's realtime socket is not connected (for example, refused with `503 Slock-Reason:
 * server_busy` by a server task recovering other sessions), foreground / focus / network-online
 * triggers only reconnect the socket and skip redundant HTTP rereads (unread counts / cross-server
 * unread summary, sync pull, sidebar order, visible conversations, agents, machines, announcements):
 * the reconnect's `rooms:joined` / catch-up already refreshes them. Marking the currently open
 * channel read still happens.
 *
 * Past this long down (longer than the ~2 min expected admission wait), the safety valve opens and
 * recovery HTTP rereads run as before. When connected (or before a socket was ever asked to
 * connect), nothing changes.
 */
const val SOCKET_DOWN_REREAD_AFTER_MILLIS: Long = 3 * 60_000L

/**
 * Whether foreground / online / background-interval HTTP rereads should run now.
 * [socketDownForMillis]: how long the socket has been down (`null` while connected or before it was
 * ever asked to connect: then rereads always run).
 */
fun shouldRereadWithSocketDown(socketDownForMillis: Long?): Boolean =
    socketDownForMillis == null || socketDownForMillis >= SOCKET_DOWN_REREAD_AFTER_MILLIS

/** Sink fed by [RaftRealtimeDropTracker] on every socket lifecycle transition. */
interface RaftSocketDowntimeSink {
    fun noteConnected(serverId: String)

    fun noteNotConnected(serverId: String)

    fun clearServer(serverId: String)
}

/**
 * Per-server socket downtime tracker (mirrors web `packages/web/src/api/socketDowntime.ts`).
 *
 * Uses wall-clock epoch milliseconds ([nowMillis], defaulting to [defaultNowMillis]) so downtime
 * still advances across mobile OS sleep/suspension (where monotonic clocks pause on iOS).
 * Keeps the earliest not-connected timestamp per server so backoff retries and refused handshakes
 * (`503 server_busy`, `503 server_draining`) never restart the 3-minute safety valve. Connecting
 * clears it.
 */
class RaftSocketDowntimeTracker(
    private val nowMillis: () -> Long = ::defaultNowMillis,
) : RaftSocketDowntimeSink {
    private val lock = SynchronizedObject()
    private val notConnectedSinceByServerId = mutableMapOf<String, Long>()
    private val connectedServerIds = mutableSetOf<String>()
    private val _disconnectedServerIds = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Reactive set of server IDs whose realtime socket is currently recorded as not connected.
     * Updated synchronously under [lock] on every socket transition so headers can show
     * "Connecting…" without polling.
     */
    val disconnectedServerIds: StateFlow<Set<String>> = _disconnectedServerIds.asStateFlow()

    private fun publishDisconnectedServerIdsLocked() {
        val next = notConnectedSinceByServerId.keys.toSet()
        if (_disconnectedServerIds.value != next) {
            _disconnectedServerIds.value = next
        }
    }

    /** The socket for [serverId] connected: no longer down. */
    override fun noteConnected(serverId: String) {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            connectedServerIds.add(key)
            if (notConnectedSinceByServerId.remove(key) != null) {
                publishDisconnectedServerIdsLocked()
            }
        }
    }

    /**
     * The socket for [serverId] is not connected (disconnected, suspended, or asked to connect
     * while not connected). Keeps the earliest time so retries and refused handshakes do not
     * restart the count.
     */
    override fun noteNotConnected(serverId: String) {
        noteNotConnected(serverId, nowMillis())
    }

    fun noteNotConnected(serverId: String, now: Long) {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            connectedServerIds.remove(key)
            if (key !in notConnectedSinceByServerId) {
                notConnectedSinceByServerId[key] = now
                publishDisconnectedServerIdsLocked()
            }
        }
    }

    /** True while [serverId]'s realtime socket is currently recorded as connected. */
    fun isConnected(serverId: String): Boolean {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return false
        return synchronized(lock) { key in connectedServerIds }
    }

    /** Earliest recorded not-connected timestamp for [serverId], or `null` if connected/untracked. */
    fun notConnectedSinceMillis(serverId: String): Long? {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        return synchronized(lock) { notConnectedSinceByServerId[key] }
    }

    /** Clears tracking for [serverId] (sign-out, server removed, or test teardown). */
    override fun clearServer(serverId: String) {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            connectedServerIds.remove(key)
            if (notConnectedSinceByServerId.remove(key) != null) {
                publishDisconnectedServerIdsLocked()
            }
        }
    }

    /** Clears all tracked servers (sign-out or tests). */
    fun reset() {
        synchronized(lock) {
            connectedServerIds.clear()
            if (notConnectedSinceByServerId.isNotEmpty()) {
                notConnectedSinceByServerId.clear()
                publishDisconnectedServerIdsLocked()
            }
        }
    }

    /**
     * Milliseconds [serverId]'s socket has been down; `null` while connected or before it was ever
     * asked to connect.
     */
    fun downForMillis(serverId: String, now: Long = nowMillis()): Long? {
        val key = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val since = synchronized(lock) { notConnectedSinceByServerId[key] } ?: return null
        return (now - since).coerceAtLeast(0L)
    }

    /**
     * Convenience wrapper over [shouldRereadWithSocketDown] for [serverId].
     * A null or blank [serverId] returns `true` (cannot prove a socket is down).
     */
    fun shouldReread(serverId: String?, now: Long = nowMillis()): Boolean {
        val key = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return shouldRereadWithSocketDown(downForMillis(key, now))
    }

    /**
     * Account-wide check for rereads not scoped to a single server (e.g. `GET /api/me/badge` or
     * rail tab order): true only while at least one tracked socket is down within the 3-minute
     * safety valve. Returns `false` when all sockets are connected, untracked, or past 3 minutes.
     */
    fun anySocketDownWithinValve(now: Long = nowMillis()): Boolean {
        val snapshot = synchronized(lock) { notConnectedSinceByServerId.values.toList() }
        if (snapshot.isEmpty()) return false
        return snapshot.any { since -> !shouldRereadWithSocketDown((now - since).coerceAtLeast(0L)) }
    }
}

/**
 * Process-wide socket downtime singleton fed by [RaftRealtimeDropTracker] (both
 * [RaftKmpRealtimeSocket] on iOS and [RaftKmpRealtimeSocketTransport] on Android/Desktop).
 */
object ProcessRaftSocketDowntime : RaftSocketDowntimeSink {
    private val stateLock = SynchronizedObject()

    @Volatile
    private var tracker = RaftSocketDowntimeTracker()
    private val _disconnectedServerIds = MutableStateFlow<Set<String>>(emptySet())

    /** Stable process-wide view of server IDs whose realtime socket is currently not connected. */
    val disconnectedServerIds: StateFlow<Set<String>> = _disconnectedServerIds.asStateFlow()

    private fun syncDisconnectedServerIdsLocked() {
        val next = tracker.disconnectedServerIds.value
        if (_disconnectedServerIds.value != next) {
            _disconnectedServerIds.value = next
        }
    }

    override fun noteConnected(serverId: String) {
        synchronized(stateLock) {
            tracker.noteConnected(serverId)
            syncDisconnectedServerIdsLocked()
        }
    }

    override fun noteNotConnected(serverId: String) {
        synchronized(stateLock) {
            tracker.noteNotConnected(serverId)
            syncDisconnectedServerIdsLocked()
        }
    }

    fun noteNotConnected(serverId: String, nowMillis: Long) {
        synchronized(stateLock) {
            tracker.noteNotConnected(serverId, nowMillis)
            syncDisconnectedServerIdsLocked()
        }
    }

    fun isConnected(serverId: String): Boolean = tracker.isConnected(serverId)

    fun notConnectedSinceMillis(serverId: String): Long? = tracker.notConnectedSinceMillis(serverId)

    fun downForMillis(serverId: String): Long? = tracker.downForMillis(serverId)

    fun downForMillis(serverId: String, nowMillis: Long): Long? = tracker.downForMillis(serverId, nowMillis)

    fun shouldReread(serverId: String?): Boolean = tracker.shouldReread(serverId)

    fun shouldReread(serverId: String?, nowMillis: Long): Boolean = tracker.shouldReread(serverId, nowMillis)

    fun anySocketDownWithinValve(): Boolean = tracker.anySocketDownWithinValve()

    override fun clearServer(serverId: String) {
        synchronized(stateLock) {
            tracker.clearServer(serverId)
            syncDisconnectedServerIdsLocked()
        }
    }

    fun reset() {
        synchronized(stateLock) {
            tracker.reset()
            syncDisconnectedServerIdsLocked()
        }
    }

    fun resetForTests(nowMillis: () -> Long = ::defaultNowMillis) {
        synchronized(stateLock) {
            tracker = RaftSocketDowntimeTracker(nowMillis = nowMillis)
            syncDisconnectedServerIdsLocked()
        }
    }
}
