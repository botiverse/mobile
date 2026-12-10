package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.TimeSource

/**
 * How long the process must have been in the background before its pooled connections are not trusted
 * on return (#proj-mobile:#602). OkHttp pings HTTP/2 connections every 10 s, so on Android a
 * connection idle that long has either answered a ping or been dropped; NSURLSession does neither.
 */
@RaftCoreInternalApi const val RAFT_FOREGROUND_CONNECTION_REFRESH_MIN_BACKGROUND_MILLIS: Long = 10_000L

/**
 * Whether a return to the foreground should replace the transport's pooled connections before the
 * catch-up reads go out (#proj-mobile:#602).
 *
 * iOS suspends a backgrounded app and reclaims its sockets, and NAT / carrier middleboxes forget idle
 * flows; NSURLSession keeps the HTTP/2 connection in its pool regardless and hands it to the first
 * request after the return, which then fails with `NSURLErrorNetworkConnectionLost` or gets no answer
 * until its timeout (the foreground sync's 5 s). Android's OkHttp never reuses such a connection: its
 * pool evicts connections idle for 90 s, it pings the rest every 10 s, and it re-runs a GET whose pooled
 * connection fails. A background of at least [minBackgroundMillis] (device time, OS sleep included) is
 * treated the same way here: the return starts on fresh connections.
 *
 * The first visibility a process reports only sets the state.
 */
@RaftCoreInternalApi class RaftForegroundConnectionRefreshPolicy(
    private val minBackgroundMillis: Long = RAFT_FOREGROUND_CONNECTION_REFRESH_MIN_BACKGROUND_MILLIS,
    private val nowMillis: () -> Long = raftDeviceTimeIncludingSleepMillis(),
) {
    private val lock = SynchronizedObject()
    private var backgroundSinceMillis: Long? = null

    /** Feeds a process visibility edge; returns the background time when the connections must be refreshed now, else null. */
    fun onProcessVisibility(foreground: Boolean): Long? =
        synchronized(lock) {
            val now = nowMillis()
            if (!foreground) {
                if (backgroundSinceMillis == null) backgroundSinceMillis = now
                return@synchronized null
            }
            val since = backgroundSinceMillis ?: return@synchronized null
            backgroundSinceMillis = null
            val backgroundMillis = now - since
            if (backgroundMillis >= minBackgroundMillis) backgroundMillis else null
        }
}

/** Device monotonic time that keeps counting through OS sleep where the platform has it; process monotonic time otherwise. */
@RaftCoreInternalApi fun raftDeviceTimeIncludingSleepMillis(): () -> Long {
    val fallbackStart = TimeSource.Monotonic.markNow()
    return {
        raftDeviceMonotonicClockSnapshotOrNull()?.boottimeMs ?: fallbackStart.elapsedNow().inWholeMilliseconds
    }
}

/** The process's [RaftForegroundConnectionRefreshPolicy], fed by [updateRaftProcessNetworkVisibility]. */
@RaftCoreInternalApi object RaftProcessForegroundConnectionRefresh {
    private val policy = RaftForegroundConnectionRefreshPolicy()

    fun onProcessVisibility(foreground: Boolean) {
        val backgroundMillis = policy.onProcessVisibility(foreground) ?: return
        RaftKtorProcessClients.refreshConnectionsIfCreated(reason = "foreground_after_background_${backgroundMillis / 1_000L}s")
    }
}

/**
 * When this process last came back to the foreground (a background → foreground edge; the first
 * visibility a process reports is not a return), in [nowMillis] time (#proj-mobile:#602).
 */
@RaftCoreInternalApi class RaftForegroundReturnClock(
    private val nowMillis: () -> Long = raftDeviceTimeIncludingSleepMillis(),
) {
    private val lock = SynchronizedObject()
    private var lastForeground: Boolean? = null
    private var lastReturnAtMillis: Long? = null

    fun onProcessVisibility(foreground: Boolean) {
        synchronized(lock) {
            if (foreground && lastForeground == false) lastReturnAtMillis = nowMillis()
            lastForeground = foreground
        }
    }

    /** Whether the process is in the foreground and came back to it at most [windowMillis] ago. */
    fun returnedWithin(windowMillis: Long): Boolean =
        synchronized(lock) {
            val at = lastReturnAtMillis ?: return@synchronized false
            lastForeground == true && nowMillis() - at in 0..windowMillis
        }
}

/** The process's [RaftForegroundReturnClock], fed by [updateRaftProcessNetworkVisibility]. */
@RaftCoreInternalApi object RaftProcessForegroundReturn {
    private val clock = RaftForegroundReturnClock()

    fun onProcessVisibility(foreground: Boolean) = clock.onProcessVisibility(foreground)

    fun returnedWithin(windowMillis: Long): Boolean = clock.returnedWithin(windowMillis)
}
