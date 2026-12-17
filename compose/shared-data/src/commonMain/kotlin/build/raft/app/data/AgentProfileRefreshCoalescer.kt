package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.ComparableTimeMark
import kotlin.time.TimeSource

/**
 * Folds a burst of `agent:updated` into one agents re-read per server (Tenny, #3948 review;
 * `botiverse/slock#19428` / `#triage:#909`): one server-wide change, e.g. renaming an app identity,
 * sends one event per bound bot, and every connected client receives the broadcast at once. The
 * first event schedules a read `[windowMillis] + [jitterMillis]()` later (one random draw per
 * burst); events arriving before it fires join that read without pushing it back and advance the
 * `notStartedBefore` boundary so the eventual fetch never joins a stale pre-event `/agents`
 * flight. An event after the read has started schedules the next one, so the last change is never
 * missed. Safe to call from any thread: [pending], [active], and [latestEventAtByServerId] are
 * only touched under [lock].
 */
@RaftCoreInternalApi class AgentProfileRefreshCoalescer(
    private val scope: CoroutineScope,
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val jitterMillis: () -> Long = { 0L },
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val refreshWithBoundary: suspend (serverId: String, notStartedBefore: ComparableTimeMark) -> Unit,
) {
    constructor(
        scope: CoroutineScope,
        windowMillis: Long = DEFAULT_WINDOW_MILLIS,
        jitterMillis: () -> Long = { 0L },
        refresh: suspend (serverId: String) -> Unit,
    ) : this(
        scope = scope,
        windowMillis = windowMillis,
        jitterMillis = jitterMillis,
        timeSource = TimeSource.Monotonic,
        refreshWithBoundary = { serverId, _ -> refresh(serverId) },
    )

    private val lock = SynchronizedObject()
    private val pending = mutableMapOf<String, Job>()
    private val active = mutableMapOf<String, MutableSet<Job>>()
    private val latestEventAtByServerId = mutableMapOf<String, ComparableTimeMark>()

    fun request(serverId: String) {
        val toStart =
            synchronized(lock) {
                val eventAt = timeSource.markNow()
                if (pending[serverId]?.isPendingOrActive() == true) {
                    latestEventAtByServerId[serverId] = eventAt
                    null
                } else {
                    val delayMillis = windowMillis.coerceAtLeast(0L) + jitterMillis().coerceAtLeast(0L)
                    lateinit var scheduled: Job
                    scheduled =
                        scope.launch(start = CoroutineStart.LAZY) {
                            var notStartedBefore: ComparableTimeMark? = null
                            var promotedToActive = false
                            try {
                                delay(delayMillis)
                                synchronized(lock) {
                                    if (scheduled.isActive && pending[serverId] === scheduled) {
                                        pending.remove(serverId)
                                        val recordedEventAt = latestEventAtByServerId.remove(serverId)
                                        if (recordedEventAt != null) {
                                            notStartedBefore = recordedEventAt
                                            active.getOrPut(serverId) { mutableSetOf() }.add(scheduled)
                                            promotedToActive = true
                                        }
                                    }
                                }
                                val boundary = notStartedBefore ?: return@launch
                                coroutineContext.ensureActive()
                                refreshWithBoundary(serverId, boundary)
                            } finally {
                                synchronized(lock) {
                                    if (pending[serverId] === scheduled) {
                                        pending.remove(serverId)
                                        latestEventAtByServerId.remove(serverId)
                                    }
                                    if (promotedToActive) {
                                        val activeForServer = active[serverId]
                                        if (activeForServer != null) {
                                            activeForServer.remove(scheduled)
                                            if (activeForServer.isEmpty()) {
                                                active.remove(serverId)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    if (scheduled.isPendingOrActive()) {
                        latestEventAtByServerId[serverId] = eventAt
                        pending[serverId] = scheduled
                        scheduled
                    } else {
                        null
                    }
                }
            }
        toStart?.start()
    }

    private fun Job.isPendingOrActive(): Boolean = !isCompleted && !isCancelled

    fun cancel(serverId: String) {
        val jobsToCancel =
            synchronized(lock) {
                latestEventAtByServerId.remove(serverId)
                buildList {
                    pending.remove(serverId)?.let(::add)
                    active.remove(serverId)?.let(::addAll)
                }
            }
        jobsToCancel.forEach { it.cancel() }
    }

    fun cancelAll() {
        val jobsToCancel =
            synchronized(lock) {
                latestEventAtByServerId.clear()
                buildList {
                    addAll(pending.values)
                    pending.clear()
                    active.values.forEach(::addAll)
                    active.clear()
                }
            }
        jobsToCancel.forEach { it.cancel() }
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 1_500L
        /** Web `slock#19428` (`#triage:#909`): random 0–5 s spread per broadcast burst. */
        const val DEFAULT_MAX_JITTER_MILLIS = 5_000L
    }
}
