package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject

/** One point event per Android background system kill found at the next launch (count only, no Hands ticket). */
const val RAFT_BACKGROUND_KILL_EVENT = "mobile.app.background_kill"

/**
 * Sends `mobile.app.background_kill` through the client trace path ([RaftClientTraceEvents], which
 * adds `clientPlatform`, `appVersion` and `app_build` and applies privacy mode and account scoping).
 *
 * The kills are read early in a launch, often before the shell has signed in and bound the trace
 * transport, and the sender drops an event with no account or transport. So events wait here, in
 * memory (at most [MaxPending]), until both are known; a process that dies first loses them (the
 * local diagnostics line stays on the device).
 */
object RaftBackgroundKillTelemetry {
    private const val MaxPending = 16

    private class Pending(val attrs: JsonObject, val occurredAtMillis: Long)

    private val lock = SynchronizedObject()
    private val pending = ArrayList<Pending>()
    private var serverId: String? = null
    private var transportBound = false

    /** Queues one event (sent now when signed in with a bound transport). Never throws. */
    fun record(attrs: JsonObject, occurredAtMillis: Long) {
        synchronized(lock) {
            if (pending.size >= MaxPending) return
            pending += Pending(attrs, occurredAtMillis)
        }
        drain()
    }

    /** Signed in to [serverId] ([RaftProductEvents.setSignedIn], after the trace account is set). */
    @RaftCoreInternalApi fun onSignedIn(serverId: String) {
        val server = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) { this.serverId = server }
        drain()
    }

    @RaftCoreInternalApi fun onSignedOut() {
        synchronized(lock) { serverId = null }
    }

    @RaftCoreInternalApi fun onTransportBound() {
        synchronized(lock) { transportBound = true }
        drain()
    }

    private fun drain() {
        val (server, events) =
            synchronized(lock) {
                val server = serverId ?: return
                if (!transportBound || pending.isEmpty()) return
                val events = pending.toList()
                pending.clear()
                server to events
            }
        events.forEach {
            runCatching { RaftClientTraceEvents.sender.emit(server, RAFT_BACKGROUND_KILL_EVENT, it.attrs, occurredAtMillis = it.occurredAtMillis) }
        }
    }
}
