package build.raft.app.core.data.diagnostics

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Display
import androidx.annotation.RequiresApi
import build.raft.app.data.RaftFrameMetricsTraceReporter
import build.raft.app.nav.RaftStackTransitionKind
import build.raft.app.nav.RaftStackTransitionListener
import build.raft.app.nav.RaftStackTransitionOutcome
import build.raft.app.nav.RaftConversationOpenAttribution
import build.raft.app.nav.RaftStackRootRecompositions
import java.lang.ref.WeakReference

/**
 * One warn line per Navigation 3 stack transition of the shell window (push, pop, predictive back
 * gesture completed or cancelled), the [RaftScrollFrameProbe] measure applied to page motion:
 * vsync cadence from the transition's start to its settled motion (frames, late frames that missed
 * at least one vsync, longest and p95 frame gap, refresh rate at start and end). Page names,
 * allowlisted conversation surfaces, and navigate-time IME state only.
 *
 * Cost: one Choreographer callback per vsync only while a transition runs; no allocation per frame.
 * Transitions are user driven (one at a time, each a few hundred ms), so every one gets its line.
 */
class RaftNavTransitionFrameProbe(
    activity: Activity,
    private val isImeOpenForActivity: (Activity) -> Boolean? = { null },
) : RaftStackTransitionListener {
    private val activityRef = WeakReference(activity)
    private var active: ActiveTransition? = null
    private var navigateNanos = -1L
    private var navigateImeOpen: Boolean? = null

    init {
        RaftConversationOpenAttribution.clockNanos = System::nanoTime
    }

    private fun readImeOpen(): Boolean? = activityRef.get()?.let(isImeOpenForActivity)

    /** The stack was asked to change (open / close): the start of the next push or pop's first frame latency. */
    fun onNavigate() {
        // Predictive-back release calls stack.back() -> onNavigate() without starting a new transition;
        // do not stamp a pending navigate while that release animation is already open.
        if (active?.kind == RaftStackTransitionKind.PredictiveBack) return
        val now = System.nanoTime()
        if (navigateNanos < 0L || now - navigateNanos >= StaleNavigateNanos) {
            navigateNanos = now
            navigateImeOpen = readImeOpen()
        }
    }

    override fun onTransitionStarted(
        kind: RaftStackTransitionKind,
        fromPage: String,
        toPage: String,
        fromSurface: String?,
        toSurface: String?,
    ) {
        active?.finish(RaftStackTransitionOutcome.Interrupted)
        val now = System.nanoTime()
        // A push / pop starts at the navigate call (its first frame may have to build the page); a
        // gesture preview at its first seek. A stale stamp (no transition followed it) is dropped.
        val requested = navigateNanos.takeIf { it >= 0L && kind != RaftStackTransitionKind.PredictiveBack && now - it < StaleNavigateNanos }
        val imeOpenAtNavigate = if (requested != null) navigateImeOpen else readImeOpen()
        navigateNanos = -1L
        navigateImeOpen = null
        val initialInterval = frameIntervalNanos()
        val transition =
            ActiveTransition(
                kind = kind,
                fromPage = fromPage,
                toPage = toPage,
                fromSurface = fromSurface,
                toSurface = toSurface,
                imeOpenAtNavigate = imeOpenAtNavigate,
                initialDisplayIntervalNanos = initialInterval,
                stats = RaftScrollFrameStats(startNanos = requested ?: now, frameIntervalNanos = initialInterval),
            )
        active = transition
        RaftConversationOpenAttribution.beginWindow()
        transition.start()
    }

    override fun onTransitionEnded(outcome: RaftStackTransitionOutcome) {
        // An interrupted transition is immediately followed by the interrupting onTransitionStarted(),
        // which consumes the navigateNanos / navigateImeOpen stamped before clearFocus ran.
        if (outcome != RaftStackTransitionOutcome.Interrupted) {
            navigateNanos = -1L
            navigateImeOpen = null
        }
        active?.finish(outcome)
    }

    /** The window left the screen mid transition: its line ends there. */
    fun onPaused() {
        navigateNanos = -1L
        navigateImeOpen = null
        active?.finish(RaftStackTransitionOutcome.Interrupted)
    }

    private fun frameIntervalNanos(): Long {
        val refreshRate =
            activityRef.get()?.window?.decorView?.display?.refreshRate?.takeIf { it > 0f } ?: DefaultRefreshRateHz
        return (1_000_000_000.0 / refreshRate.toDouble()).toLong()
    }

    private inner class ActiveTransition(
        val kind: RaftStackTransitionKind,
        private val fromPage: String,
        private val toPage: String,
        private val fromSurface: String?,
        private val toSurface: String?,
        private val imeOpenAtNavigate: Boolean?,
        initialDisplayIntervalNanos: Long,
        private val stats: RaftScrollFrameStats,
    ) : Choreographer.FrameCallback, DisplayManager.DisplayListener {
        private var finished = false
        private var firstFrameNanos = -1L
        private var displayListenerRegistered = false
        private var trackedDisplayId: Int = Display.INVALID_DISPLAY
        private var displayManager: DisplayManager? = null
        private var displayFrameIntervalNanos: Long = initialDisplayIntervalNanos
        // #proj-mobile:#603: the shell's recomposition counters at the start (the push frame's
        // own shell recompositions run after this, in the same frame's later side effects).
        private val shellBodyAtStart = RaftStackRootRecompositions.shellBody
        private val shellTabAtStart = RaftStackRootRecompositions.shellTab
        private val vsyncCallback: Any? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                createVsyncCallback()
            } else {
                null
            }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun createVsyncCallback(): Choreographer.VsyncCallback =
            Choreographer.VsyncCallback { frameData ->
                if (finished) return@VsyncCallback
                val timelines = frameData.frameTimelines
                val timelineIntervalNanos =
                    raftFrameTimelineIntervalNanos(timelines.size) { index ->
                        timelines[index].expectedPresentationTimeNanos
                    }
                val liveInterval = maxOf(displayFrameIntervalNanos, timelineIntervalNanos ?: 0L)
                onVsyncSample(frameData.frameTimeNanos, liveInterval)
            }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun postVsyncCallbackApi33(callback: Any) {
            Choreographer.getInstance().postVsyncCallback(callback as Choreographer.VsyncCallback)
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun removeVsyncCallbackApi33(callback: Any) {
            Choreographer.getInstance().removeVsyncCallback(callback as Choreographer.VsyncCallback)
        }

        fun start() {
            attachDisplayListener()
            postNextFrame()
        }

        private fun postNextFrame() {
            val cb = vsyncCallback
            if (cb != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                postVsyncCallbackApi33(cb)
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        private fun removeNextFrame() {
            val cb = vsyncCallback
            if (cb != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                removeVsyncCallbackApi33(cb)
            } else {
                Choreographer.getInstance().removeFrameCallback(this)
            }
        }

        private fun attachDisplayListener() {
            val currentActivity = activityRef.get() ?: return
            val display =
                currentActivity.window?.decorView?.display
                    ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching { currentActivity.display }.getOrNull()
                    } else {
                        @Suppress("DEPRECATION")
                        currentActivity.windowManager?.defaultDisplay
                    }
                    ?: return
            val manager =
                currentActivity.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                    ?: return
            trackedDisplayId = display.displayId
            runCatching {
                manager.registerDisplayListener(this, Handler(Looper.getMainLooper()))
                displayManager = manager
                displayListenerRegistered = true
            }
        }

        private fun detachDisplayListener() {
            if (!displayListenerRegistered) return
            displayListenerRegistered = false
            val manager = displayManager
            displayManager = null
            if (manager != null) {
                runCatching { manager.unregisterDisplayListener(this) }
            }
        }

        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (finished || displayId != trackedDisplayId) return
            val updated = frameIntervalNanos()
            displayFrameIntervalNanos = updated
            stats.onFrameIntervalChanged(updated)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (finished) return
            onVsyncSample(frameTimeNanos, displayFrameIntervalNanos)
        }

        private fun onVsyncSample(frameTimeNanos: Long, liveFrameIntervalNanos: Long) {
            if (firstFrameNanos < 0L) {
                firstFrameNanos = frameTimeNanos
                RaftConversationOpenAttribution.markFirstFrame(frameTimeNanos)
            }
            stats.onVsync(frameTimeNanos, liveFrameIntervalNanos)
            postNextFrame()
        }

        fun finish(outcome: RaftStackTransitionOutcome) {
            if (finished) return
            finished = true
            removeNextFrame()
            val hadLiveRateTracking = displayListenerRegistered || vsyncCallback != null
            detachDisplayListener()
            if (active === this) active = null
            if (!hadLiveRateTracking) {
                stats.onFrameIntervalChanged(frameIntervalNanos())
            }
            val firstFrameMs = raftNavTransitionFirstFrameMs(stats.startNanos, firstFrameNanos)
            val shellRecompositions = RaftStackRootRecompositions.shellBody - shellBodyAtStart
            val shellTabRecompositions = RaftStackRootRecompositions.shellTab - shellTabAtStart
            val summary = stats.summary(System.nanoTime())
            val endFrameIntervalNanos = summary.endFrameIntervalNanos
            val attribution = RaftConversationOpenAttribution.endWindow(stats.startNanos)
            RaftAppLog.w(
                Tag,
                raftNavTransitionFramesLine(
                    kind = kind,
                    outcome = outcome,
                    fromPage = fromPage,
                    toPage = toPage,
                    firstFrameMs = firstFrameMs,
                    summary = summary,
                    endFrameIntervalNanos = endFrameIntervalNanos,
                    fromSurface = fromSurface,
                    toSurface = toSurface,
                    imeOpenAtNavigate = imeOpenAtNavigate,
                    shellRecompositions = shellRecompositions,
                    shellTabRecompositions = shellTabRecompositions,
                    attribution = attribution,
                ),
            )
            RaftFrameMetricsTraceReporter.reportNavTransition(
                navKind = kind.wire,
                outcome = outcome.wire,
                fromPage = fromPage,
                toPage = toPage,
                firstFrameMs = firstFrameMs,
                durationMs = summary.durationMs,
                frames = summary.frames,
                jankFrames = summary.jankFrames,
                longestFrameMs = summary.longestFrameMs,
                longestFrameStartMs = summary.longestFrameStartMs,
                p95FrameMs = summary.p95FrameMs,
                frameIntervalNanos = summary.frameIntervalNanos,
                endFrameIntervalNanos = endFrameIntervalNanos,
                deviceModel = Build.MODEL,
                osVersion = Build.VERSION.RELEASE,
                fromSurface = fromSurface,
                toSurface = toSurface,
                imeOpenAtNavigate = imeOpenAtNavigate,
                shellRecompositions = shellRecompositions,
                shellTabRecompositions = shellTabRecompositions,
                firstListMessagesMs = attribution?.firstListMessagesMs,
                replyRebaselineMs = attribution?.replyRebaselineMs,
                replyRebaselineOnMain = attribution?.replyRebaselineOnMain,
                listRecompositionsAfterFirstFrame = attribution?.listRecompositionsAfterFirstFrame,
            )
        }
    }

    private companion object {
        const val Tag = "SlockNavTransitionFrames"
        const val DefaultRefreshRateHz = 60f
        const val StaleNavigateNanos = 1_000_000_000L
    }
}

/**
 * The `nav_transition_frames` line: kind, outcome, the two page names, optional conversation
 * surfaces and navigate-time IME state, [firstFrameMs] (navigate call or gesture start to the first
 * frame after it; -1 with none), then the scroll_frames fields. durationMs runs from the same start,
 * so it includes the first frame's latency.
 */
internal fun raftNavTransitionFramesLine(
    kind: RaftStackTransitionKind,
    outcome: RaftStackTransitionOutcome,
    fromPage: String,
    toPage: String,
    firstFrameMs: Long,
    summary: RaftScrollFrameStats.Summary,
    endFrameIntervalNanos: Long = summary.endFrameIntervalNanos,
    fromSurface: String? = null,
    toSurface: String? = null,
    imeOpenAtNavigate: Boolean? = null,
    shellRecompositions: Long? = null,
    shellTabRecompositions: Long? = null,
    attribution: RaftConversationOpenAttribution.Snapshot? = null,
): String {
    val extras =
        buildString {
            fromSurface?.let { append(" fromSurface=").append(it) }
            toSurface?.let { append(" toSurface=").append(it) }
            imeOpenAtNavigate?.let { append(" imeOpen=").append(it) }
            shellRecompositions?.let { append(" shellRecomp=").append(it) }
            shellTabRecompositions?.let { append(" shellTabRecomp=").append(it) }
            // #proj-mobile:#729: same origin as firstFrameMs and firstListMessagesMs.
            summary.longestFrameStartMs?.let { append(" longestFrameStartMs=").append(it) }
            // #proj-mobile:#269: conversation work inside the window (absent fields: not captured).
            attribution?.firstListMessagesMs?.let { append(" firstListMessagesMs=").append(it) }
            attribution?.replyRebaselineMs?.let { append(" replyRebaselineMs=").append(it) }
            attribution?.replyRebaselineOnMain?.let { append(" replyRebaselineOnMain=").append(it) }
            attribution?.listRecompositionsAfterFirstFrame?.let { append(" listRecompAfterFirstFrame=").append(it) }
        }
    return "nav_transition_frames kind=${kind.wire} outcome=${outcome.wire} from=$fromPage to=$toPage$extras " +
        "firstFrameMs=$firstFrameMs " + summary.wireFields(endFrameIntervalNanos = endFrameIntervalNanos)
}

/** Start to first frame in whole ms (a vsync stamped just before the start counts 0); -1 when no frame came. */
internal fun raftNavTransitionFirstFrameMs(startNanos: Long, firstFrameNanos: Long): Long =
    if (firstFrameNanos < 0L) -1L else (firstFrameNanos - startNanos).coerceAtLeast(0L) / 1_000_000L
