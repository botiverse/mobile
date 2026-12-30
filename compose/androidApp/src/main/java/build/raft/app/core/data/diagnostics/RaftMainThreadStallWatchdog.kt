package build.raft.app.core.data.diagnostics

import android.app.Activity
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

internal data class RaftMainThreadStackSample(
    val threadState: String,
    val stackSummary: String,
)

internal data class RaftMainThreadStallReport(
    val pageName: String,
    val state: String,
    val durationMs: Long,
    val sampledAtMs: Long?,
    val threadState: String,
    val stackSummary: String,
    val suppressedCount: Int = 0,
    val suppressedMaxMs: Long = 0L,
) {
    fun toLogLine(): String =
        buildString {
            append("main_thread_stall")
            append(" page=").append(pageName.ifBlank { "unknown" })
            append(" state=").append(state)
            append(" durationMs=").append(durationMs)
            if (sampledAtMs != null) {
                append(" sampledAtMs=").append(sampledAtMs)
            }
            append(" threadState=").append(threadState)
            if (suppressedCount > 0) {
                append(" suppressedCount=").append(suppressedCount)
                append(" suppressedMaxMs=").append(suppressedMaxMs)
            }
            append(" stack=").append(stackSummary.ifBlank { "none" })
        }
}

/**
 * Pure deterministic state machine for continuous in-screen main-thread stall detection
 * (#wg-mobile-feedback:#401). Existing frame probes only sample resume (3 s), nav transitions, and
 * active scroll; this detector catches static-screen / tap / input freezes while an activity is
 * resumed and captures a bounded main-thread stack sample once the stall crosses [stallThresholdMs].
 */
internal class RaftMainThreadStallDetector(
    private val stallThresholdMs: Long = StallThresholdMs,
    private val ongoingEmitThresholdMs: Long = OngoingEmitThresholdMs,
    private val minEmitIntervalMs: Long = MinEmitIntervalMs,
) {
    private var pingPending: Boolean = false
    private var pingPostedAtMs: Long = 0L
    private var activeStallSample: RaftMainThreadStackSample? = null
    private var activeStallSampledAtMs: Long? = null
    private var activeStallOngoingEmitted: Boolean = false
    private var lastEmitAtMs: Long = Long.MIN_VALUE
    private var suppressedCount: Int = 0
    private var suppressedMaxMs: Long = 0L

    fun hasPendingPing(): Boolean = pingPending

    fun needsStackSample(nowMs: Long, pingAcked: Boolean, debuggerAttached: Boolean): Boolean {
        if (debuggerAttached || !pingPending || pingAcked || activeStallSample != null) return false
        return (nowMs - pingPostedAtMs) >= stallThresholdMs
    }

    fun attachStackSample(sample: RaftMainThreadStackSample?, nowMs: Long) {
        if (!pingPending || activeStallSample != null) return
        activeStallSample = sample
        activeStallSampledAtMs = (nowMs - pingPostedAtMs).coerceAtLeast(0L)
    }

    fun onPingPosted(nowMs: Long) {
        pingPending = true
        pingPostedAtMs = nowMs
        activeStallSample = null
        activeStallSampledAtMs = null
        activeStallOngoingEmitted = false
    }

    fun onTick(
        nowMs: Long,
        pingAcked: Boolean,
        ackedAtMs: Long,
        pageName: String,
        debuggerAttached: Boolean,
        captureSample: () -> RaftMainThreadStackSample?,
    ): RaftMainThreadStallReport? {
        if (debuggerAttached) {
            resetPendingPing()
            return null
        }
        if (!pingPending) return null
        if (pingAcked) {
            val durationMs = (ackedAtMs - pingPostedAtMs).coerceAtLeast(0L)
            val sample = activeStallSample
            val sampledAtMs = activeStallSampledAtMs
            val ongoingWasEmitted = activeStallOngoingEmitted
            resetPendingPing()
            if (durationMs < stallThresholdMs) return null
            return emitOrSuppress(
                nowMs = nowMs,
                forceEmit = ongoingWasEmitted,
                pageName = pageName,
                state = "resolved",
                durationMs = durationMs,
                sampledAtMs = sampledAtMs,
                sample = sample,
            )
        }
        val elapsedMs = (nowMs - pingPostedAtMs).coerceAtLeast(0L)
        if (elapsedMs < stallThresholdMs) return null
        if (activeStallSample == null) {
            activeStallSample = captureSample()
            activeStallSampledAtMs = elapsedMs
        }
        if (!activeStallOngoingEmitted && elapsedMs >= ongoingEmitThresholdMs) {
            if (isWithinCooldown(nowMs)) {
                // Do not increment suppressedCount on every 250 ms tick while a single ongoing stall
                // stays inside cooldown; recovery (`resolved`) or pause (`paused_while_stalled`)
                // accounts for the stall once accurately, and if cooldown expires while still stuck
                // we will still emit `ongoing`.
                return null
            }
            val report =
                emitOrSuppress(
                    nowMs = nowMs,
                    forceEmit = false,
                    pageName = pageName,
                    state = "ongoing",
                    durationMs = elapsedMs,
                    sampledAtMs = activeStallSampledAtMs,
                    sample = activeStallSample,
                )
            if (report != null) {
                activeStallOngoingEmitted = true
            }
            return report
        }
        return null
    }

    fun onPaused(
        nowMs: Long,
        pageName: String,
        pingAcked: Boolean = false,
        ackedAtMs: Long = nowMs,
        debuggerAttached: Boolean = false,
    ): RaftMainThreadStallReport? {
        if (debuggerAttached) {
            resetPendingPing()
            suppressedCount = 0
            suppressedMaxMs = 0L
            return null
        }
        val pendingReport =
            if (pingPending) {
                val durationMs =
                    if (pingAcked) {
                        (ackedAtMs - pingPostedAtMs).coerceAtLeast(0L)
                    } else {
                        (nowMs - pingPostedAtMs).coerceAtLeast(0L)
                    }
                val sample = activeStallSample
                val sampledAtMs = activeStallSampledAtMs
                val ongoingWasEmitted = activeStallOngoingEmitted
                resetPendingPing()
                if (durationMs >= stallThresholdMs && (pingAcked || !ongoingWasEmitted)) {
                    val suppressed = suppressedCount
                    val suppressedMax = suppressedMaxMs
                    suppressedCount = 0
                    suppressedMaxMs = 0L
                    lastEmitAtMs = nowMs
                    RaftMainThreadStallReport(
                        pageName = pageName,
                        state = if (pingAcked) "resolved" else "paused_while_stalled",
                        durationMs = durationMs,
                        sampledAtMs = sampledAtMs,
                        threadState = sample?.threadState ?: "unknown",
                        stackSummary = sample?.stackSummary ?: if (pingAcked) "recovered_before_sample" else "unsampled",
                        suppressedCount = suppressed,
                        suppressedMaxMs = suppressedMax,
                    )
                } else {
                    null
                }
            } else {
                null
            }
        if (pendingReport != null) return pendingReport
        if (suppressedCount > 0) {
            val count = suppressedCount
            val maxMs = suppressedMaxMs
            suppressedCount = 0
            suppressedMaxMs = 0L
            return RaftMainThreadStallReport(
                pageName = pageName,
                state = "suppressed_flush",
                durationMs = maxMs,
                sampledAtMs = null,
                threadState = "none",
                stackSummary = "none",
                suppressedCount = count,
                suppressedMaxMs = maxMs,
            )
        }
        return null
    }

    private fun isWithinCooldown(nowMs: Long): Boolean =
        lastEmitAtMs != Long.MIN_VALUE && (nowMs - lastEmitAtMs) < minEmitIntervalMs

    private fun emitOrSuppress(
        nowMs: Long,
        forceEmit: Boolean,
        pageName: String,
        state: String,
        durationMs: Long,
        sampledAtMs: Long?,
        sample: RaftMainThreadStackSample?,
    ): RaftMainThreadStallReport? {
        if (!forceEmit && isWithinCooldown(nowMs)) {
            suppressedCount += 1
            if (durationMs > suppressedMaxMs) suppressedMaxMs = durationMs
            return null
        }
        val suppressed = suppressedCount
        val suppressedMax = suppressedMaxMs
        suppressedCount = 0
        suppressedMaxMs = 0L
        lastEmitAtMs = nowMs
        return RaftMainThreadStallReport(
            pageName = pageName,
            state = state,
            durationMs = durationMs,
            sampledAtMs = sampledAtMs,
            threadState = sample?.threadState ?: "unknown",
            stackSummary = sample?.stackSummary ?: "recovered_before_sample",
            suppressedCount = suppressed,
            suppressedMaxMs = suppressedMax,
        )
    }

    private fun resetPendingPing() {
        pingPending = false
        pingPostedAtMs = 0L
        activeStallSample = null
        activeStallSampledAtMs = null
        activeStallOngoingEmitted = false
    }

    companion object {
        const val ProbeIntervalMs: Long = 250L
        const val StallThresholdMs: Long = 500L
        const val OngoingEmitThresholdMs: Long = 2_000L
        const val MinEmitIntervalMs: Long = 5_000L
    }
}

/**
 * Formats a main-thread stack trace into a compact single-line summary containing only class names,
 * method names, and line numbers (zero runtime values / zero PII).
 */
internal fun formatMainThreadStack(
    frames: Array<StackTraceElement>,
    maxFrames: Int = 14,
    maxChars: Int = 1_200,
): String {
    if (frames.isEmpty()) return "empty"
    val out = StringBuilder()
    var written = 0
    for (frame in frames) {
        if (written >= maxFrames) break
        val className = shortenStackClassName(frame.className)
        val location =
            when {
                frame.isNativeMethod -> "(Native)"
                frame.lineNumber >= 0 -> ":${frame.lineNumber}"
                else -> ""
            }
        val token = "$className.${frame.methodName}$location"
        val sepLen = if (written == 0) 0 else 1
        if (out.length + sepLen + token.length > maxChars) break
        if (written > 0) out.append(';')
        out.append(token)
        written += 1
    }
    return if (out.isEmpty()) "empty" else out.toString()
}

private fun shortenStackClassName(className: String): String =
    when {
        className.startsWith("build.raft.app.") -> "raft.${className.removePrefix("build.raft.app.")}"
        className.startsWith("androidx.compose.") -> "compose.${className.removePrefix("androidx.compose.")}"
        className.startsWith("kotlinx.coroutines.") -> "kc.${className.removePrefix("kotlinx.coroutines.")}"
        className.startsWith("android.") -> "a.${className.removePrefix("android.")}"
        className.startsWith("java.") -> "j.${className.removePrefix("java.")}"
        else -> className
    }

/**
 * Foreground-only continuous main-thread stall watchdog (#wg-mobile-feedback:#401).
 *
 * Runs a single daemon thread that parks completely (`lock.wait()`) whenever no activity is
 * resumed, so backgrounded/cached processes incur zero wakeups and remain OS-freezer friendly.
 * While resumed, posts one pre-allocated ping Runnable every 250 ms to the main Looper and logs a
 * persisted `SlockMainThreadWatchdog` warn line with main-thread stack whenever a ping is delayed
 * by >= 500 ms.
 */
object RaftMainThreadStallWatchdog {
    private const val Tag = "SlockMainThreadWatchdog"

    private val lock = Object()
    private val detector = RaftMainThreadStallDetector()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val pingSequence = AtomicLong(0L)
    private val ackedSequence = AtomicLong(0L)
    private val ackedAtMillis = AtomicLong(0L)
    private val pingRunnable =
        Runnable {
            ackedAtMillis.set(SystemClock.elapsedRealtime())
            ackedSequence.set(pingSequence.get())
        }

    private var threadStarted = false
    private var activeActivityRef: WeakReference<Activity>? = null
    @Volatile private var activePageName: String = ""
    private var active = false

    fun onActivityResumed(activity: Activity, pageName: String) {
        synchronized(lock) {
            activeActivityRef = WeakReference(activity)
            activePageName = pageName
            active = true
            ensureThreadLocked()
            lock.notifyAll()
        }
    }

    fun onActivityPaused(activity: Activity) {
        val report: RaftMainThreadStallReport?
        synchronized(lock) {
            val current = activeActivityRef?.get()
            if (current != null && current !== activity) return
            active = false
            activeActivityRef = null
            mainHandler.removeCallbacks(pingRunnable)
            report =
                detector.onPaused(
                    nowMs = SystemClock.elapsedRealtime(),
                    pageName = activePageName,
                    pingAcked = ackedSequence.get() >= pingSequence.get(),
                    ackedAtMs = ackedAtMillis.get(),
                    debuggerAttached = isDebuggerAttached(),
                )
            lock.notifyAll()
        }
        report?.let(::emitReport)
    }

    fun onAppHidden() {
        val report: RaftMainThreadStallReport?
        synchronized(lock) {
            if (!active) return
            active = false
            activeActivityRef = null
            mainHandler.removeCallbacks(pingRunnable)
            report =
                detector.onPaused(
                    nowMs = SystemClock.elapsedRealtime(),
                    pageName = activePageName,
                    pingAcked = ackedSequence.get() >= pingSequence.get(),
                    ackedAtMs = ackedAtMillis.get(),
                    debuggerAttached = isDebuggerAttached(),
                )
            lock.notifyAll()
        }
        report?.let(::emitReport)
    }

    private fun ensureThreadLocked() {
        if (threadStarted) return
        threadStarted = true
        Thread(::runLoop, "SlockMainThreadWatchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun runLoop() {
        while (true) {
            var reportToEmit: RaftMainThreadStallReport? = null
            var sampleSeqToCapture: Long? = null
            var sampleRequestedAtMs = 0L
            synchronized(lock) {
                while (!active) {
                    try {
                        lock.wait()
                    } catch (_: InterruptedException) {
                        // Daemon watchdog stays alive across spurious interrupts.
                    }
                }
                val nowMs = SystemClock.elapsedRealtime()
                val debuggerAttached = isDebuggerAttached()
                if (!detector.hasPendingPing()) {
                    if (!debuggerAttached) {
                        val nextSeq = pingSequence.incrementAndGet()
                        ackedSequence.set(nextSeq - 1L)
                        detector.onPingPosted(nowMs)
                        if (!mainHandler.post(pingRunnable)) {
                            // Main looper exiting; treat as inactive.
                            detector.onPaused(nowMs, activePageName, debuggerAttached = true)
                        }
                    }
                } else {
                    val currentSeq = pingSequence.get()
                    val isAcked = ackedSequence.get() >= currentSeq
                    if (detector.needsStackSample(nowMs, pingAcked = isAcked, debuggerAttached = debuggerAttached)) {
                        sampleSeqToCapture = currentSeq
                        sampleRequestedAtMs = nowMs
                    } else {
                        reportToEmit =
                            detector.onTick(
                                nowMs = nowMs,
                                pingAcked = isAcked,
                                ackedAtMs = ackedAtMillis.get(),
                                pageName = activePageName,
                                debuggerAttached = debuggerAttached,
                                captureSample = { null },
                            )
                        if (isAcked && !debuggerAttached && active) {
                            val nextSeq = pingSequence.incrementAndGet()
                            ackedSequence.set(nextSeq - 1L)
                            detector.onPingPosted(nowMs)
                            if (!mainHandler.post(pingRunnable)) {
                                detector.onPaused(nowMs, activePageName, debuggerAttached = true)
                            }
                        }
                    }
                }
            }
            if (sampleSeqToCapture != null) {
                // Capture main-thread stack trace outside `lock` so main-thread lifecycle hooks
                // (`onActivityResumed`/`onActivityPaused`/`onAppHidden`) never block on ART stack
                // sampling (#wg-mobile-feedback:#401).
                val captured = captureMainThreadSample()
                synchronized(lock) {
                    if (active && pingSequence.get() == sampleSeqToCapture && detector.hasPendingPing()) {
                        detector.attachStackSample(captured, sampleRequestedAtMs)
                        val nowMs = SystemClock.elapsedRealtime()
                        val isAcked = ackedSequence.get() >= sampleSeqToCapture
                        val debuggerAttached = isDebuggerAttached()
                        reportToEmit =
                            detector.onTick(
                                nowMs = nowMs,
                                pingAcked = isAcked,
                                ackedAtMs = ackedAtMillis.get(),
                                pageName = activePageName,
                                debuggerAttached = debuggerAttached,
                                captureSample = { captured },
                            )
                        if (isAcked && !debuggerAttached && active) {
                            val nextSeq = pingSequence.incrementAndGet()
                            ackedSequence.set(nextSeq - 1L)
                            detector.onPingPosted(nowMs)
                            if (!mainHandler.post(pingRunnable)) {
                                detector.onPaused(nowMs, activePageName, debuggerAttached = true)
                            }
                        }
                    }
                }
            }
            reportToEmit?.let(::emitReport)
            synchronized(lock) {
                if (active) {
                    try {
                        lock.wait(RaftMainThreadStallDetector.ProbeIntervalMs)
                    } catch (_: InterruptedException) {
                        // Re-check active state immediately.
                    }
                }
            }
        }
    }

    private fun captureMainThreadSample(): RaftMainThreadStackSample? =
        runCatching {
            val mainThread = Looper.getMainLooper().thread
            val state = mainThread.state.name
            val stack = formatMainThreadStack(mainThread.stackTrace)
            RaftMainThreadStackSample(threadState = state, stackSummary = stack)
        }.getOrNull()

    private fun isDebuggerAttached(): Boolean =
        runCatching { Debug.isDebuggerConnected() || Debug.waitingForDebugger() }.getOrDefault(false)

    private fun emitReport(report: RaftMainThreadStallReport) {
        RaftAppLog.w(Tag, report.toLogLine())
    }
}
