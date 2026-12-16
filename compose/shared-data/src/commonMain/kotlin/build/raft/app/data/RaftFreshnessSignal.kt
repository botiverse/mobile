package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.data.realtime.shouldRereadWithSocketDown
import kotlin.random.Random
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** Why what the app shows may have fallen behind (#proj-mobile:#198, raft-design freshness rule 1). */
enum class RaftFreshnessTrigger(val wireName: String) {
    /** The process came back to the foreground: pushes stop while it is in the background. */
    Foreground("foreground"),

    /** A server's realtime socket (re)joined its rooms: pushes sent while it was down were missed. */
    Reconnect("reconnect"),

    /** The device's network came back: reads that failed meanwhile may succeed now. */
    NetworkRestored("network"),
}

/**
 * One "re-check what you show" moment. [serverId] and [transportEpoch] (the host's number for that
 * server's socket connection) are set for [RaftFreshnessTrigger.Reconnect] only, and so is [afterDrop]:
 * the socket came back by itself after a drop the app did not cause (a deploy drops every client at
 * once; data/realtime/RaftRealtimeConnectionCauses.kt), not a connection the app opened (back in the
 * foreground after it closed the socket in the background).
 */
data class RaftFreshnessEvent(
    val trigger: RaftFreshnessTrigger,
    val serverId: String? = null,
    val transportEpoch: Long? = null,
    val afterDrop: Boolean = false,
)

/**
 * The one process-wide signal that what the app shows may be stale (#proj-mobile:#198 ②): the app
 * came back to the foreground, a server's realtime socket rejoined its rooms, or the network came
 * back. Data owners (stores) subscribe with an outcome-tracked [RaftFreshnessGate] and
 * re-read silently (Background priority, single-flight, content kept); nothing listens to the
 * platform lifecycle on its own.
 *
 * Fed by the platform hosts' process visibility owner ([RaftStaleReadRecoverySignals.onProcessVisibility]),
 * the realtime ingress's rooms-joined signal and the host's authoritative-online network event
 * ([RaftSharedStoreProvider]). Coalescing per page/store is the subscriber's job
 * ([RaftFreshnessGate]): the sources may fire close together for one return.
 */
object RaftFreshnessSignal {
    private val mutableEvents =
        MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val events: SharedFlow<RaftFreshnessEvent> = mutableEvents.asSharedFlow()

    fun onForeground() {
        mutableEvents.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
    }

    /**
     * [transportEpoch]: the socket connection that came back; its `connected` and `rooms:joined` share it.
     * [afterDrop]: it came back by itself after a drop the app did not cause ([RaftFreshnessEvent.afterDrop]).
     */
    fun onReconnected(serverId: String, transportEpoch: Long, afterDrop: Boolean = false) {
        val id = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        mutableEvents.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, id, transportEpoch.takeIf { it > 0L }, afterDrop))
    }

    fun onNetworkRestored() {
        mutableEvents.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
    }
}

/** raft-design freshness rule 1: events of one return within this window are one catch-up. */
const val RAFT_FRESHNESS_COALESCE_MILLIS = 10_000L

/**
 * raft-design freshness.md (#1411, #proj-mobile:#198): a foreground return while the server's
 * realtime socket never dropped, less than one minute after the last check, needs no redundant read.
 */
const val RAFT_FRESHNESS_CONNECTED_FOREGROUND_SKIP_MILLIS = 60_000L

/**
 * Turns [RaftFreshnessSignal] events into at most one catch-up per return for one subscriber.
 *
 * - [RaftFreshnessTrigger.Reconnect] counts only for the subscriber's own server. A socket
 *   connection the gate has not seen for that server ([RaftFreshnessEvent.transportEpoch]) is the
 *   moment pushes resume, so it always catches up, however recent the last catch-up is; the same
 *   connection reported again (`connected`, then `rooms:joined`) does not. One without an epoch is
 *   coalesced like the two below.
 * - [RaftFreshnessTrigger.Foreground] is skipped when the server's realtime socket stayed
 *   continuously connected ([liveConnectionToken] non-null and unchanged since the last check) and
 *   less than [connectedForegroundSkipMillis] (60 s) has elapsed (raft-design freshness.md).
 * - [RaftFreshnessTrigger.Foreground] and [RaftFreshnessTrigger.NetworkRestored] are skipped when a
 *   catch-up ran less than [coalesceMillis] ago (one return fires several of them).
 * - While the subscriber is not visible, one event is kept and fires when it shows again
 *   (HarmonyOS widgets: record while hidden, refresh once visible): the first, or a new socket
 *   connection once one arrives, which then fires whatever the window says.
 *
 * Not thread-safe: confine it to one coroutine (the UI thread or the store's).
 */
class RaftFreshnessGate(
    private val foreground: Boolean = true,
    private val reconnect: Boolean = true,
    private val coalesceMillis: Long = RAFT_FRESHNESS_COALESCE_MILLIS,
    private val nowMillis: () -> Long,
    /**
     * When true, [lastCatchUpAt] is stamped only when [onCatchUpCompleted] reports success, so a
     * failed foreground catch-up never consumes the coalescing window and a later
     * [RaftFreshnessTrigger.NetworkRestored] or [RaftFreshnessTrigger.Reconnect] retries
     * immediately (#wg-mobile-feedback:#273). While a tracked catch-up is in flight, an arriving
     * trigger is queued and returned from [onCatchUpCompleted] if needed.
     */
    private val trackOutcome: Boolean = false,
    private val connectedForegroundSkipMillis: Long = RAFT_FRESHNESS_CONNECTED_FOREGROUND_SKIP_MILLIS,
    private val liveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
    private val socketDownForMillis: (serverId: String) -> Long? = ProcessRaftSocketDowntime::downForMillis,
) {
    private var lastCatchUpAt: Long? = null
    private var lastCatchUpServerId: String? = null
    private var lastCatchUpConnectionToken: Long? = null
    private var lastRealtimeSyncAt: Long? = null

    /** The last socket connection seen per server: a page may move to another server. */
    private val lastTransportEpochs = mutableMapOf<String, Long>()
    private var pending: RaftFreshnessTrigger? = null
    private var pendingServerId: String? = null

    /** The kept event is a new socket connection: it fires inside the coalescing window too. */
    private var pendingNewConnection = false

    private var inFlight = false
    private var inFlightServerId: String? = null
    private var inFlightConnectionToken: Long? = null
    private var queuedWhileInFlight: RaftFreshnessTrigger? = null
    private var queuedWhileInFlightServerId: String? = null
    private var queuedWhileInFlightForce = false
    private var acceptedEventSeq = 0L

    /** Monotonic counter incremented only when [onEvent] accepts (fires or queues) an event. */
    fun acceptedEventCount(): Long = acceptedEventSeq

    fun onEvent(event: RaftFreshnessEvent, serverId: String?, visible: Boolean): RaftFreshnessTrigger? {
        val trigger = classify(event, serverId) ?: return null
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        // Reconnect admission gate (#wg-mobile-sync:#439, botiverse/slock#18100): while the
        // server's socket is down < 3 min, Foreground / NetworkRestored skip HTTP rereads because
        // the reconnect's rooms:joined refreshes them. Reconnect itself always runs.
        if (
            (trigger == RaftFreshnessTrigger.Foreground || trigger == RaftFreshnessTrigger.NetworkRestored) &&
            normalizedServerId != null &&
            !shouldRereadWithSocketDown(socketDownForMillis(normalizedServerId))
        ) {
            return null
        }
        val newConnection = trigger == RaftFreshnessTrigger.Reconnect && noteNewConnection(event)
        acceptedEventSeq += 1L
        if (!visible) {
            recordPending(trigger, newConnection, normalizedServerId)
            return null
        }
        val force = newConnection || pendingNewConnection
        if (trackOutcome && inFlight) {
            // Preserve the trigger while an async catch-up is running so a NetworkRestored or
            // Reconnect arriving before a hanging Foreground read fails is never lost.
            pending = null
            pendingServerId = null
            pendingNewConnection = false
            recordQueuedWhileInFlight(trigger, force, normalizedServerId)
            return null
        }
        // A kept event is answered by this catch-up (or was just answered by a recent one).
        pending = null
        pendingServerId = null
        pendingNewConnection = false
        return fire(trigger, force, normalizedServerId)
    }

    fun onVisibilityChanged(visible: Boolean, serverId: String? = null): RaftFreshnessTrigger? {
        if (!visible) return null
        val trigger = pending ?: return null
        val force = pendingNewConnection
        val effectiveServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: pendingServerId
        pending = null
        pendingServerId = null
        pendingNewConnection = false
        if (trackOutcome && inFlight) {
            recordQueuedWhileInFlight(trigger, force, effectiveServerId)
            return null
        }
        return fire(trigger, force, effectiveServerId)
    }

    /** True while an outcome-tracked catch-up is currently running. */
    fun isInFlight(): Boolean = trackOutcome && inFlight

    /**
     * Records that a realtime push updated this subscriber, so a silent pull within
     * [coalesceMillis] (10 s) knows the page is already current (#proj-mobile:#512) without
     * altering [lastCatchUpAt] or foreground/reconnect catch-up rules.
     */
    fun noteRealtimeSync() {
        lastRealtimeSyncAt = nowMillis()
    }

    /**
     * Decides whether a silent pull-to-refresh release on a realtime-covered page should run a
     * background incremental sync (#proj-mobile:#512), sharing this gate's single-flight lock and
     * [coalesceMillis] (10 s) window with foreground / reconnect catch-up (#proj-mobile:#500) and
     * realtime pushes ([noteRealtimeSync]).
     *
     * Never skipped by [connectedForegroundSkipMillis] (the user explicitly pulled). When
     * [trackOutcome] is true and this returns true, [inFlight] is marked true and the caller must
     * report the result via [onCatchUpCompleted].
     */
    fun tryStartSilentPull(serverId: String? = null): Boolean {
        if (trackOutcome && inFlight) return false
        val now = nowMillis()
        val recentSync =
            when {
                lastCatchUpAt != null && lastRealtimeSyncAt != null -> maxOf(lastCatchUpAt!!, lastRealtimeSyncAt!!)
                lastCatchUpAt != null -> lastCatchUpAt
                else -> lastRealtimeSyncAt
            }
        if (recentSync != null && now >= recentSync && now - recentSync < coalesceMillis) return false
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        val currentToken = normalizedServerId?.let(liveConnectionToken)
        if (trackOutcome) {
            inFlight = true
            inFlightServerId = normalizedServerId
            inFlightConnectionToken = currentToken
        } else {
            lastCatchUpAt = now
            lastCatchUpServerId = normalizedServerId
            lastCatchUpConnectionToken = currentToken
        }
        return true
    }

    /**
     * Records that an external catch-up (e.g. `SharedForegroundReconciler`'s foreground refresh)
     * started for this subscriber without going through [onEvent], so a [RaftFreshnessTrigger.NetworkRestored]
     * arriving while it is in flight is latched instead of dropped.
     */
    fun onExternalCatchUpStarted(serverId: String? = null) {
        if (trackOutcome) {
            inFlight = true
            val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
            inFlightServerId = normalizedServerId
            inFlightConnectionToken = normalizedServerId?.let(liveConnectionToken)
        }
    }

    /**
     * Reports the outcome of the catch-up returned by [onEvent] / [onVisibilityChanged].
     *
     * - [succeeded] true: commits [lastCatchUpAt] so subsequent non-forced events within
     *   [coalesceMillis] coalesce. If a new-connection reconnect arrived while this catch-up was
     *   in flight, returns it (when [visible]) or keeps it pending.
     * - [succeeded] false: clears [lastCatchUpAt] so the failed read does not block a later
     *   [RaftFreshnessTrigger.NetworkRestored] / [RaftFreshnessTrigger.Reconnect] within
     *   [coalesceMillis]. If another trigger arrived while this failed catch-up was running,
     *   returns it immediately (when [visible]) or keeps it pending.
     */
    fun onCatchUpCompleted(succeeded: Boolean, visible: Boolean = true): RaftFreshnessTrigger? {
        val queued = queuedWhileInFlight
        val queuedServerId = queuedWhileInFlightServerId
        val queuedForce = queuedWhileInFlightForce
        val completedServerId = inFlightServerId
        val completedToken = inFlightConnectionToken
        inFlight = false
        inFlightServerId = null
        inFlightConnectionToken = null
        queuedWhileInFlight = null
        queuedWhileInFlightServerId = null
        queuedWhileInFlightForce = false
        if (succeeded) {
            lastCatchUpAt = nowMillis()
            lastCatchUpServerId = completedServerId
            lastCatchUpConnectionToken = completedToken
            if (queued != null && queuedForce) {
                return dispatchFollowUp(queued, force = true, visible = visible, serverId = queuedServerId)
            }
            return null
        }
        lastCatchUpAt = null
        lastCatchUpServerId = null
        lastCatchUpConnectionToken = null
        if (queued != null) {
            return dispatchFollowUp(queued, force = queuedForce, visible = visible, serverId = queuedServerId)
        }
        return null
    }

    /**
     * Moves an outcome-tracked catch-up that was postponed before running (e.g., an `afterDrop`
     * reconnect whose route became hidden during the jitter wait) back to [pending] so it fires
     * as soon as the route becomes visible again.
     */
    fun deferInFlightUntilVisible(
        trigger: RaftFreshnessTrigger,
        force: Boolean,
        serverId: String?,
    ) {
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: inFlightServerId
        val queued = queuedWhileInFlight
        val queuedServerId = queuedWhileInFlightServerId
        val queuedForce = queuedWhileInFlightForce
        inFlight = false
        inFlightServerId = null
        inFlightConnectionToken = null
        queuedWhileInFlight = null
        queuedWhileInFlightServerId = null
        queuedWhileInFlightForce = false
        recordPending(trigger, force, normalizedServerId)
        if (queued != null) {
            recordPending(queued, queuedForce, queuedServerId)
        }
    }

    fun reset() {
        lastCatchUpAt = null
        lastCatchUpServerId = null
        lastCatchUpConnectionToken = null
        lastRealtimeSyncAt = null
        lastTransportEpochs.clear()
        pending = null
        pendingServerId = null
        pendingNewConnection = false
        inFlight = false
        inFlightServerId = null
        inFlightConnectionToken = null
        queuedWhileInFlight = null
        queuedWhileInFlightServerId = null
        queuedWhileInFlightForce = false
    }

    private fun dispatchFollowUp(
        trigger: RaftFreshnessTrigger,
        force: Boolean,
        visible: Boolean,
        serverId: String?,
    ): RaftFreshnessTrigger? {
        if (!visible) {
            recordPending(trigger, force, serverId)
            return null
        }
        return fire(trigger, force, serverId)
    }

    private fun recordPending(trigger: RaftFreshnessTrigger, force: Boolean, serverId: String?) {
        if (pending == null || (force && !pendingNewConnection)) {
            pending = trigger
            pendingServerId = serverId
        } else if (serverId != null) {
            pendingServerId = serverId
        }
        pendingNewConnection = pendingNewConnection || force
    }

    private fun recordQueuedWhileInFlight(trigger: RaftFreshnessTrigger, force: Boolean, serverId: String?) {
        if (queuedWhileInFlight == null || (force && !queuedWhileInFlightForce)) {
            queuedWhileInFlight = trigger
            queuedWhileInFlightServerId = serverId
        } else if (serverId != null) {
            queuedWhileInFlightServerId = serverId
        }
        queuedWhileInFlightForce = queuedWhileInFlightForce || force
    }

    private fun classify(event: RaftFreshnessEvent, serverId: String?): RaftFreshnessTrigger? =
        when (event.trigger) {
            RaftFreshnessTrigger.Foreground -> if (foreground) event.trigger else null
            RaftFreshnessTrigger.NetworkRestored -> if (reconnect) event.trigger else null
            RaftFreshnessTrigger.Reconnect -> {
                val own = serverId?.trim()?.takeIf { it.isNotEmpty() }
                when {
                    !reconnect || own == null || event.serverId != own -> null
                    // The same connection again (`connected` + `rooms:joined`): already caught up or kept.
                    event.transportEpoch != null && lastTransportEpochs[own] == event.transportEpoch -> null
                    else -> event.trigger
                }
            }
        }

    /** Records the connection of an own-server reconnect; false when the event does not name one. */
    private fun noteNewConnection(event: RaftFreshnessEvent): Boolean {
        val server = event.serverId ?: return false
        val epoch = event.transportEpoch ?: return false
        lastTransportEpochs[server] = epoch
        return true
    }

    private fun fire(trigger: RaftFreshnessTrigger, force: Boolean, serverId: String?): RaftFreshnessTrigger? {
        val now = nowMillis()
        val last = lastCatchUpAt
        if (!force && last != null && now - last < coalesceMillis) return null
        if (
            !force &&
            (trigger == RaftFreshnessTrigger.Foreground || trigger == RaftFreshnessTrigger.NetworkRestored) &&
            serverId != null &&
            !shouldRereadWithSocketDown(socketDownForMillis(serverId))
        ) {
            return null
        }
        if (
            !force &&
            trigger == RaftFreshnessTrigger.Foreground &&
            connectedForegroundSkipMillis > 0L &&
            last != null &&
            now >= last &&
            now - last < connectedForegroundSkipMillis &&
            serverId != null &&
            serverId == lastCatchUpServerId
        ) {
            val currentToken = liveConnectionToken(serverId)
            if (currentToken != null && currentToken == lastCatchUpConnectionToken) {
                return null
            }
        }
        val currentToken = serverId?.let(liveConnectionToken)
        if (trackOutcome) {
            inFlight = true
            inFlightServerId = serverId
            inFlightConnectionToken = currentToken
        } else {
            lastCatchUpAt = now
            lastCatchUpServerId = serverId
            lastCatchUpConnectionToken = currentToken
        }
        return trigger
    }
}

/**
 * Shares one random `0..RECONNECT_REFETCH_JITTER_MAX_MILLIS` wait across Activity/Home,
 * Activity unread summary, and followed-task unread catch-ups after an unsolicited socket drop
 * (`afterDrop = true`, `#wg-mobile-sync:#543` / `#proj-o11y:#79`), so all three fire as one
 * delayed catch-up wave rather than three separate timers or an immediate deploy storm.
 */
@RaftCoreInternalApi class RaftAfterDropCatchUpScheduler(
    private val scope: CoroutineScope,
    private val delayMillis: () -> Long = { reconnectRefetchJitterMillis(Random.Default) },
    private val logger: (String) -> Unit = {},
) {
    private data class EntryKey(val source: String, val serverId: String)

    private data class ScheduledEntry(
        val action: () -> Unit,
        val onCancelled: (() -> Unit)? = null,
    )

    private class Batch(val delayMillis: Long) {
        val entries = LinkedHashMap<EntryKey, ScheduledEntry>()
        var timer: Job? = null
    }

    private val lock = SynchronizedObject()
    private var activeBatch: Batch? = null

    /**
     * Queues [action] for `([source], [serverId])` on the active shared delay batch, or starts
     * a new batch with one random delay if none is running. Returns the batch's wait in ms.
     *
     * [onCancelled], when provided, is invoked outside the scheduler lock if this entry is later
     * dropped by [cancelServer] or [reset] (not by owner-initiated [cancel] or normal firing).
     */
    fun schedule(
        source: String,
        serverId: String,
        onCancelled: (() -> Unit)? = null,
        action: () -> Unit,
    ): Long {
        val cleanSource = source.trim()
        val cleanServerId = serverId.trim()
        if (cleanSource.isEmpty() || cleanServerId.isEmpty()) {
            action()
            return 0L
        }
        val key = EntryKey(cleanSource, cleanServerId)
        val entry = ScheduledEntry(action = action, onCancelled = onCancelled)
        var startedBatch: Batch? = null
        val waitMillis =
            synchronized(lock) {
                val existing = activeBatch
                if (existing != null) {
                    existing.entries[key] = entry
                    existing.delayMillis
                } else {
                    val wait = delayMillis().coerceAtLeast(0L)
                    val created = Batch(wait)
                    created.entries[key] = entry
                    activeBatch = created
                    startedBatch = created
                    wait
                }
            }
        startedBatch?.let { created ->
            logger("after_drop_catch_up_scheduled source=$cleanSource serverId=$cleanServerId delayMs=$waitMillis")
            startTimer(created)
        } ?: logger("after_drop_catch_up_joined source=$cleanSource serverId=$cleanServerId delayMs=$waitMillis")
        return waitMillis
    }

    /** Removes a pending entry for [source] (all servers when [serverId] is null); cancels the timer if empty. */
    fun cancel(source: String, serverId: String? = null) {
        val cleanSource = source.trim()
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        var emptied: Batch? = null
        synchronized(lock) {
            val current = activeBatch ?: return
            val keys =
                current.entries.keys.filter { key ->
                    key.source == cleanSource && (cleanServerId == null || key.serverId == cleanServerId)
                }
            keys.forEach { current.entries.remove(it) }
            if (current.entries.isEmpty()) {
                activeBatch = null
                emptied = current
            }
        }
        emptied?.timer?.cancel()
    }

    /** Drops every waiting entry for [serverId] (e.g., server access lost) and notifies their `onCancelled` hooks. */
    fun cancelServer(serverId: String) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        var emptied: Batch? = null
        val removedCallbacks = mutableListOf<Pair<EntryKey, () -> Unit>>()
        synchronized(lock) {
            val current = activeBatch ?: return
            val keys = current.entries.keys.filter { it.serverId == cleanServerId }
            keys.forEach { key ->
                current.entries.remove(key)?.onCancelled?.let { cb -> removedCallbacks += key to cb }
            }
            if (current.entries.isEmpty()) {
                activeBatch = null
                emptied = current
            }
        }
        emptied?.timer?.cancel()
        notifyCancelled(removedCallbacks)
    }

    /** Cancels all pending delayed catch-ups (sign-out, account/environment switch) and notifies `onCancelled` hooks. */
    fun reset(reason: String) {
        val removedCallbacks = mutableListOf<Pair<EntryKey, () -> Unit>>()
        val cancelled =
            synchronized(lock) {
                val batch = activeBatch ?: return@synchronized null
                activeBatch = null
                batch.entries.forEach { (key, entry) ->
                    entry.onCancelled?.let { cb -> removedCallbacks += key to cb }
                }
                batch.entries.clear()
                batch
            }
        cancelled?.timer?.cancel()
        if (cancelled != null) {
            logger("after_drop_catch_up_reset reason=$reason")
        }
        notifyCancelled(removedCallbacks)
    }

    private fun notifyCancelled(callbacks: List<Pair<EntryKey, () -> Unit>>) {
        callbacks.forEach { (key, callback) ->
            try {
                callback()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                logger(
                    "after_drop_catch_up_cancel_callback_failed source=${key.source} serverId=${key.serverId} " +
                        "type=${error::class.simpleName ?: "unknown"}"
                )
            }
        }
    }

    private fun startTimer(batch: Batch) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (batch.delayMillis > 0L) delay(batch.delayMillis)
                val actions =
                    synchronized(lock) {
                        if (activeBatch !== batch) return@launch
                        activeBatch = null
                        batch.entries.entries.map { (key, entry) -> key to entry.action }
                    }
                logger(
                    "after_drop_catch_up_fire delayMs=${batch.delayMillis} " +
                        "entries=${actions.joinToString(",") { "${it.first.source}:${it.first.serverId}" }}"
                )
                actions.forEach { (key, action) ->
                    try {
                        action()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        logger(
                            "after_drop_catch_up_failed source=${key.source} serverId=${key.serverId} " +
                                "type=${error::class.simpleName ?: "unknown"}"
                        )
                    }
                }
            }
        val shouldStart =
            synchronized(lock) {
                if (activeBatch === batch) {
                    batch.timer = job
                    true
                } else {
                    false
                }
            }
        if (shouldStart) job.start() else job.cancel()
    }
}
