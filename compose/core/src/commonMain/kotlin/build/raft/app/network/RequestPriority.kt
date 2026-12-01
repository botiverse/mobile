package build.raft.app.network

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class RaftRequestPriority {
    Foreground,
    Visible,
    Background
}

// Keep user-visible requests high while still bounding background/bulk work.
const val RAFT_DEFAULT_MAX_FOREGROUND_REQUESTS = 64
const val RAFT_DEFAULT_MAX_VISIBLE_REQUESTS = 32
const val RAFT_DEFAULT_MAX_BACKGROUND_REQUESTS = 16

class RaftRequestTimeoutException(message: String) : Exception(message)

class RaftRequestPriorityElement(
    val priority: RaftRequestPriority,
    val requestKey: String? = null,
    val reason: String? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftRequestPriorityElement>
}

suspend fun <T> withRaftRequestPriority(
    priority: RaftRequestPriority,
    key: String? = null,
    reason: String? = null,
    block: suspend () -> T
): T = withContext(RaftRequestPriorityElement(priority, key, reason)) { block() }

/**
 * Told by [RaftRequestScheduler] when the request running in its coroutine has to wait for a
 * Background slot ([onQueued]) and when it leaves for the wire ([onSent]). A caller that shares
 * identical requests uses it to let a later identical ask join one that has not been sent yet.
 * Each callback fires at most once per request.
 */
class RaftRequestQueueListener(
    val onQueued: () -> Unit,
    val onSent: () -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RaftRequestQueueListener>
}

/**
 * How long after the network comes back, or a dropped socket reconnects, Background requests are
 * capped (#proj-mobile:#504). artin's 12-01 recovery sent 55 inbox, 93 channel and 38 message reads
 * in a few minutes; client-config took 17 s and the feedback list 14 s on the phone against ≤1.5 s
 * on the server: they waited behind the burst on the same connection.
 */
const val RAFT_RECONNECT_BURST_WINDOW_MILLIS: Long = 15_000L

/** Background requests in flight at once during [RAFT_RECONNECT_BURST_WINDOW_MILLIS]. */
const val RAFT_RECONNECT_BURST_MAX_BACKGROUND_IN_FLIGHT: Int = 4

/**
 * Runs every request at once under its wall-clock bound; lanes are separated by the HTTP engine (one
 * OkHttp Dispatcher / NSURLSession per priority), not here.
 *
 * One exception (#proj-mobile:#504): for a short window after [limitBackgroundFor] (the network came
 * back, a dropped socket reconnected), at most that many Background reads are in flight; the rest
 * wait their turn. Foreground and Visible requests never wait, nor does a Background write
 * (`burstCapped = false`: telemetry, read receipts and uploads are not the catch-up burst). Time
 * spent waiting does not count against a request's own timeout.
 */
class RaftRequestScheduler(
    private val requestTimeoutMillis: Long = 30_000,
    private val logger: (String) -> Unit = {},
    private val nowMillis: () -> Long = schedulerMonotonicMillisClock(),
) {
    private data class BackgroundAdmission(
        val limitUntilMillis: Long = Long.MIN_VALUE,
        val maxInFlight: Int = Int.MAX_VALUE,
        val inFlight: Int = 0,
        val version: Long = 0L,
    )

    private val backgroundAdmission = MutableStateFlow(BackgroundAdmission())

    /** Background requests in flight now, for tests and diagnostics. */
    val backgroundInFlight: Int get() = backgroundAdmission.value.inFlight

    /**
     * Caps Background requests at [maxInFlight] for the next [durationMillis] (a later call extends
     * the window). Requests already in flight finish; new ones wait for a slot or the window's end.
     */
    fun limitBackgroundFor(
        durationMillis: Long = RAFT_RECONNECT_BURST_WINDOW_MILLIS,
        maxInFlight: Int = RAFT_RECONNECT_BURST_MAX_BACKGROUND_IN_FLIGHT,
    ) {
        require(maxInFlight > 0)
        val until = nowMillis() + durationMillis
        backgroundAdmission.update {
            it.copy(
                limitUntilMillis = maxOf(it.limitUntilMillis, until),
                maxInFlight = maxInFlight,
                version = it.version + 1,
            )
        }
        logger("request_background_limit maxInFlight=$maxInFlight windowMs=$durationMillis")
    }

    suspend fun <T> run(
        priority: RaftRequestPriority,
        key: String? = null,
        reason: String? = null,
        /**
         * Per-request wall-clock override (task #788). Null keeps the ordinary
         * [requestTimeoutMillis] bound. Streaming uploads pass a backstop that
         * sits strictly above the transport's authoritative total budget so
         * the two deadlines never race: the transport terminal always wins,
         * and this bound only fires if the transport deadline machinery
         * itself fails.
         */
        timeoutMillis: Long? = null,
        /** False for writes: a Background write is never held by the reconnect burst cap. */
        burstCapped: Boolean = true,
        block: suspend () -> T
    ): T {
        // Fail fast before logging or running any undispatched preamble of [block] if the caller
        // is already cancelled (e.g. an outer withTimeout expired).
        currentCoroutineContext().ensureActive()
        val listener = currentCoroutineContext()[RaftRequestQueueListener]
        val holdsSlot = priority == RaftRequestPriority.Background && burstCapped
        // Takes a slot only once admitted; a cancellation while queued takes none.
        val queuedMs = if (holdsSlot) admitBackground(listener) else 0L
        val startedAt = TimeSource.Monotonic.markNow()
        // From here the slot is held: anything that throws, even the listener or the log, releases it.
        try {
            listener?.onSent?.invoke()
            logStart(priority, key, reason, queuedMs = queuedMs)
            return runWithTimeout(priority, key, reason, timeoutMillis, block)
        } finally {
            if (holdsSlot) {
                backgroundAdmission.update { it.copy(inFlight = it.inFlight - 1, version = it.version + 1) }
            }
            logFinish(
                priority = priority,
                key = key,
                reason = reason,
                queuedMs = queuedMs,
                runningMs = startedAt.elapsedNow().inWholeMilliseconds
            )
        }
    }

    /** Takes a Background slot, waiting while the burst cap is full; returns the time waited. */
    private suspend fun admitBackground(listener: RaftRequestQueueListener?): Long {
        val waitStarted = nowMillis()
        var notifiedQueued = false
        while (true) {
            val state = backgroundAdmission.value
            val now = nowMillis()
            val limited = now < state.limitUntilMillis && state.inFlight >= state.maxInFlight
            if (!limited) {
                if (backgroundAdmission.compareAndSet(state, state.copy(inFlight = state.inFlight + 1, version = state.version + 1))) {
                    return (nowMillis() - waitStarted).coerceAtLeast(0L)
                }
                continue
            }
            if (!notifiedQueued) {
                notifiedQueued = true
                listener?.onQueued?.invoke()
            }
            // Wake on any change (a slot freed, the window moved) or when the window ends.
            withTimeoutOrNull((state.limitUntilMillis - now).coerceAtLeast(1L)) {
                backgroundAdmission.first { it.version != state.version }
            }
        }
    }

    private class SchedulerOutcome<T>(val value: T)

    private suspend fun <T> runWithTimeout(
        priority: RaftRequestPriority,
        key: String?,
        reason: String?,
        timeoutMillis: Long?,
        block: suspend () -> T
    ): T {
        val effectiveTimeoutMillis = timeoutMillis ?: requestTimeoutMillis
        // Use withTimeoutOrNull with a value box so kotlinx.coroutines matches timeout ownership
        // by coroutine identity: outer or inner-block TimeoutCancellationExceptions propagate
        // untouched, while only this scheduler's own deadline returns null.
        val outcome = withTimeoutOrNull(effectiveTimeoutMillis) { SchedulerOutcome(block()) }
        if (outcome != null) return outcome.value
        // If an outer timeout/cancellation raced with our own deadline (or effectiveTimeoutMillis
        // was non-positive on an already-cancelled coroutine), rethrow the outer job's own
        // CancellationException so an outer withTimeoutOrNull still matches its handle.
        currentCoroutineContext().ensureActive()
        throw RaftRequestTimeoutException(
            "Raft request timed out after ${effectiveTimeoutMillis}ms " +
                "priority=$priority key=${key.orEmpty()} reason=${reason.orEmpty()}"
        )
    }

    private fun logStart(
        priority: RaftRequestPriority,
        key: String?,
        reason: String?,
        queuedMs: Long
    ) {
        logger(
            "request_start priority=$priority lane=${priority.laneName()} " +
                "key=${key.orEmpty()} reason=${reason.orEmpty()} queuedMs=$queuedMs"
        )
    }

    private fun logFinish(
        priority: RaftRequestPriority,
        key: String?,
        reason: String?,
        queuedMs: Long,
        runningMs: Long
    ) {
        logger(
            "request_finish priority=$priority lane=${priority.laneName()} " +
                "key=${key.orEmpty()} reason=${reason.orEmpty()} queuedMs=$queuedMs runningMs=$runningMs"
        )
    }

    private fun RaftRequestPriority.laneName(): String =
        when (this) {
            RaftRequestPriority.Foreground -> "foreground"
            RaftRequestPriority.Visible -> "visible"
            RaftRequestPriority.Background -> "background"
        }
}

private fun schedulerMonotonicMillisClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
