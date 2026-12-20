package build.raft.app.shared

import android.os.SystemClock
import build.raft.app.compat.ui.RaftImeDiagnostics
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.nav.RaftStackTransitionKind
import build.raft.app.nav.RaftStackTransitionListener
import build.raft.app.nav.RaftStackTransitionOutcome

/*
 * dm:@artin:#236 (Android): the host's side of the `ime_diag` lines (see RaftImeDiagnostics):
 * predictive back gestures, the window's IME insets animations and dispatches, and the stack's
 * predictive back previews. Warn level so they reach the feedback diagnostics log with verbose
 * diagnostics off; keys and numbers only.
 */

internal fun imeDiagLog(message: String) {
    RaftAppLog.w(RaftImeDiagnostics.TAG, "ime_diag $message")
}

internal fun imeDiagId(value: Any): String = Integer.toHexString(System.identityHashCode(value))

internal fun imeDiagFraction(value: Float): String = ((value * 100f).toInt() / 100f).toString()

/**
 * Coalesces the window inset dispatch lines: a line only when what it reports changed, and at most
 * [maxLinesPerWindow] lines per [windowMillis] (the rest counted into the next line).
 */
internal class ImeDiagInsetsLineLimiter(
    private val maxLinesPerWindow: Int = 12,
    private val windowMillis: Long = 1_000L,
    private val nowMillis: () -> Long = SystemClock::uptimeMillis,
) {
    private var lastKey: String? = null
    private var windowStartMillis = Long.MIN_VALUE
    private var linesInWindow = 0
    private var suppressed = 0

    /** The line to write for [key] (with any suppressed count), or null to write nothing. */
    fun admit(key: String): String? {
        if (key == lastKey) return null
        lastKey = key
        val now = nowMillis()
        if (windowStartMillis == Long.MIN_VALUE || now - windowStartMillis >= windowMillis) {
            windowStartMillis = now
            linesInWindow = 0
        }
        if (linesInWindow >= maxLinesPerWindow) {
            suppressed++
            return null
        }
        linesInWindow++
        val line = if (suppressed > 0) "$key suppressedBefore=$suppressed" else key
        suppressed = 0
        return line
    }
}

/** Per IME animation progress memory: a progress line on its first frame and when it passes half. */
internal class ImeDiagAnimationProgress {
    var frames = 0
    var loggedHalf = false
    var lastImePx = -1
}

/**
 * Wraps the stack's transition listener (the frame probe) with `ime_diag stack_back_*` lines for
 * predictive back previews: which page it started on and whether it completed or was cancelled.
 */
internal class ImeDiagStackTransitions(
    private val delegate: RaftStackTransitionListener,
    private val windowState: () -> String,
) : RaftStackTransitionListener {
    private var activeKind: RaftStackTransitionKind? = null

    override fun onTransitionStarted(
        kind: RaftStackTransitionKind,
        fromPage: String,
        toPage: String,
        fromSurface: String?,
        toSurface: String?,
    ) {
        activeKind = kind
        if (kind == RaftStackTransitionKind.PredictiveBack) {
            imeDiagLog("stack_back_preview_start from=$fromPage to=$toPage ${windowState()}")
        }
        delegate.onTransitionStarted(kind, fromPage, toPage, fromSurface, toSurface)
    }

    override fun onTransitionEnded(outcome: RaftStackTransitionOutcome) {
        if (activeKind == RaftStackTransitionKind.PredictiveBack) {
            imeDiagLog("stack_back_preview_end outcome=${outcome.wire} ${windowState()}")
        }
        activeKind = null
        delegate.onTransitionEnded(outcome)
    }
}
