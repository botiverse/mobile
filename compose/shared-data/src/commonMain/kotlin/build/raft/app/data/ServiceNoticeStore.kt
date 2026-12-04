package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Process-level service notices surfaced in the app shell (mirrors web `store/serviceNotice.ts`,
 * `botiverse/slock#18208`, `#proj-deploy:#50`).
 */
@RaftCoreInternalApi enum class ServiceNoticeKind {
    PrimaryUnavailable,
}

/**
 * Outcome of one lightweight recovery probe (`GET /servers`, once per attempt).
 * Any non-503 HTTP response counts as [Answered] and clears the outage notice.
 */
@RaftCoreInternalApi sealed interface ServiceProbeResult {
    data object Answered : ServiceProbeResult
    data class Unavailable(val retryAfterMillis: Long? = null) : ServiceProbeResult
    data object NoAnswer : ServiceProbeResult
}

@RaftCoreInternalApi object ServiceNoticeConfig {
    /** Minimum time the outage notice stays visible so alternating answers don't cause flicker. */
    const val MIN_SHOWN_MILLIS: Long = 5_000L

    /** Probe backoff parameters (mirrors web `SERVICE_PROBE`). */
    const val PROBE_DEFAULT_DELAY_MILLIS: Long = 5_000L
    const val PROBE_MIN_DELAY_MILLIS: Long = 1_000L
    const val PROBE_MAX_DELAY_MILLIS: Long = 60_000L
    const val PROBE_MAX_JITTER_MILLIS: Long = 1_000L
}

/**
 * Single process-level store owned by `RaftSharedStoreProvider` (never per-screen).
 *
 * - Shown on the first non-`replica_conflict` `503 primary_unavailable` response.
 * - Cleared on the first successful response (or non-503 probe answer), held for at least
 *   [ServiceNoticeConfig.MIN_SHOWN_MILLIS] so alternating responses never make the banner flicker.
 * - While active, runs at most ONE lightweight probe (`GET /servers`), respecting `Retry-After`
 *   with jitter and doubling backoff capped at 60s, pausing when the app is backgrounded and
 *   probing immediately on foreground resume.
 * - Also carries the one-shot `signedOutServerUnconfirmed` notice when `Settings > Log out` hits
 *   `503 primary_unavailable`, so the notice survives the transition to the sign-in screen.
 */
@RaftCoreInternalApi class ServiceNoticeStore(
    private val scope: CoroutineScope,
    private val foreground: StateFlow<Boolean> = RaftStaleReadRecoverySignals.foreground,
    private val clockMillis: () -> Long = ::defaultNowMillis,
    private val random: () -> Double = { Random.nextDouble() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    private val lock = SynchronizedObject()
    private val mutableKind = MutableStateFlow<ServiceNoticeKind?>(null)
    val kind: StateFlow<ServiceNoticeKind?> = mutableKind.asStateFlow()

    private val mutablePendingSignedOutServerUnconfirmed = MutableStateFlow(false)
    val pendingSignedOutServerUnconfirmed: StateFlow<Boolean> =
        mutablePendingSignedOutServerUnconfirmed.asStateFlow()

    private var shownAtMillis: Long = 0L
    private var clearJob: Job? = null

    private var probe: (suspend () -> ServiceProbeResult)? = null
    private var foregroundObserverJob: Job? = null
    private var probeTimerJob: Job? = null
    private var probeRunJob: Job? = null
    private var probeInFlight: Boolean = false
    private var lastProbeDelayMillis: Long = 0L

    /** Called by the HTTP layer when a non-`replica_conflict` `503 primary_unavailable` arrives. */
    fun notePrimaryUnavailable(retryAfterMillis: Long? = null) {
        synchronized(lock) {
            cancelPendingClearLocked()
            if (mutableKind.value != ServiceNoticeKind.PrimaryUnavailable) {
                shownAtMillis = clockMillis()
                mutableKind.value = ServiceNoticeKind.PrimaryUnavailable
                diagnosticsLogger("service_notice_shown kind=primary_unavailable retryAfterMs=${retryAfterMillis ?: -1}")
            }
            scheduleProbeLocked(retryAfterMillis)
        }
    }

    /** Called when any request succeeds (or the recovery probe receives a non-503 answer). */
    fun noteServiceAnswered() {
        synchronized(lock) {
            if (mutableKind.value == null || clearJob?.isActive == true) return
            stopProbeLocked()
            val remaining = shownAtMillis + ServiceNoticeConfig.MIN_SHOWN_MILLIS - clockMillis()
            if (remaining <= 0L) {
                mutableKind.value = null
                diagnosticsLogger("service_notice_cleared immediate=true")
                return
            }
            clearJob =
                scope.launch {
                    sleep(remaining)
                    synchronized(lock) {
                        if (clearJob === coroutineContext[Job]) {
                            clearJob = null
                            mutableKind.value = null
                            diagnosticsLogger("service_notice_cleared immediate=false")
                        }
                    }
                }
        }
    }

    /** Records that local sign-out succeeded while `POST /auth/logout` hit `503 primary_unavailable`. */
    fun noteSignedOutServerUnconfirmed() {
        mutablePendingSignedOutServerUnconfirmed.value = true
    }

    /** Consumes the pending unconfirmed-sign-out notice once shown by the active overlay. */
    fun consumeSignedOutServerUnconfirmed(): Boolean =
        synchronized(lock) {
            if (!mutablePendingSignedOutServerUnconfirmed.value) return@synchronized false
            mutablePendingSignedOutServerUnconfirmed.value = false
            true
        }

    /**
     * Installs the single process-level recovery probe. Paused while [foreground] is `false`;
     * returning to foreground triggers an immediate probe when the notice is active.
     */
    fun installProbe(next: suspend () -> ServiceProbeResult): () -> Unit {
        synchronized(lock) {
            foregroundObserverJob?.cancel()
            probe = next
            var wasForeground = foreground.value
            foregroundObserverJob =
                scope.launch {
                    foreground.collect { isForeground ->
                        val becameForeground = isForeground && !wasForeground
                        wasForeground = isForeground
                        if (!isForeground) {
                            synchronized(lock) {
                                probeTimerJob?.cancel()
                                probeTimerJob = null
                            }
                        } else if (becameForeground) {
                            triggerImmediateProbeOnForeground()
                        }
                    }
                }
            scheduleProbeLocked(null)
        }
        return {
            synchronized(lock) {
                foregroundObserverJob?.cancel()
                foregroundObserverJob = null
                if (probe === next) {
                    probe = null
                }
                stopProbeLocked()
            }
        }
    }

    /** Clears all timers, probe state, and notices (tests). */
    fun reset() {
        synchronized(lock) {
            cancelPendingClearLocked()
            stopProbeLocked()
            probeInFlight = false
            shownAtMillis = 0L
            mutableKind.value = null
            mutablePendingSignedOutServerUnconfirmed.value = false
        }
    }

    private fun probeWantedLocked(): Boolean =
        probe != null && mutableKind.value != null && clearJob?.isActive != true

    private fun cancelPendingClearLocked() {
        clearJob?.cancel()
        clearJob = null
    }

    private fun stopProbeLocked() {
        probeTimerJob?.cancel()
        probeTimerJob = null
        probeRunJob?.cancel()
        probeRunJob = null
        probeInFlight = false
        lastProbeDelayMillis = 0L
    }

    private fun scheduleProbeLocked(retryAfterMillis: Long?) {
        if (!probeWantedLocked() || probeTimerJob?.isActive == true || probeInFlight) return
        if (!foreground.value) return
        val hinted =
            maxOf(
                ServiceNoticeConfig.PROBE_MIN_DELAY_MILLIS,
                retryAfterMillis ?: ServiceNoticeConfig.PROBE_DEFAULT_DELAY_MILLIS,
            )
        val base =
            minOf(
                ServiceNoticeConfig.PROBE_MAX_DELAY_MILLIS,
                maxOf(hinted, lastProbeDelayMillis * 2L),
            )
        lastProbeDelayMillis = base
        val waitMillis = base + randomJitterMillis(ServiceNoticeConfig.PROBE_MAX_JITTER_MILLIS, random)
        diagnosticsLogger("service_notice_probe_scheduled delayMs=$waitMillis")
        probeTimerJob =
            scope.launch {
                sleep(waitMillis)
                val shouldLaunch =
                    synchronized(lock) {
                        if (probeTimerJob === coroutineContext[Job]) {
                            probeTimerJob = null
                        }
                        foreground.value && probeWantedLocked() && !probeInFlight
                    }
                if (shouldLaunch) {
                    launchProbe()
                }
            }
    }

    private fun triggerImmediateProbeOnForeground() {
        val shouldLaunch =
            synchronized(lock) {
                if (!foreground.value || !probeWantedLocked() || probeInFlight) return@synchronized false
                probeTimerJob?.cancel()
                probeTimerJob = null
                true
            }
        if (shouldLaunch) {
            diagnosticsLogger("service_notice_probe_foreground_resume")
            launchProbe()
        }
    }

    private fun launchProbe() {
        val ask =
            synchronized(lock) {
                if (!foreground.value || !probeWantedLocked() || probeInFlight) return
                val installed = probe ?: return
                probeInFlight = true
                installed
            }
        val job =
            scope.launch {
                val result =
                    try {
                        ask()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        ServiceProbeResult.NoAnswer
                    } finally {
                        synchronized(lock) {
                            probeInFlight = false
                            if (probeRunJob === coroutineContext[Job]) {
                                probeRunJob = null
                            }
                        }
                    }
                when (result) {
                    ServiceProbeResult.Answered -> noteServiceAnswered()
                    is ServiceProbeResult.Unavailable ->
                        synchronized(lock) { scheduleProbeLocked(result.retryAfterMillis) }
                    ServiceProbeResult.NoAnswer ->
                        synchronized(lock) { scheduleProbeLocked(null) }
                }
            }
        synchronized(lock) {
            if (probeInFlight) {
                probeRunJob = job
            }
        }
    }
}
