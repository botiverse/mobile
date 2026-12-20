package build.raft.app.compat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import build.raft.app.raftLogWarn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * dm:@artin:#236 (Android): after a predictive back gesture was cancelled, the next keyboard opened
 * but the composer stayed at the bottom. #7053 guessed at a user-driven IME animation that never
 * ended; these lines settle what really happened on a device. Every line starts with `ime_diag`
 * (tag [TAG]) and carries keys and numbers only, never user text. Warn level, so they reach the
 * feedback diagnostics log with verbose diagnostics off.
 *
 * Main thread only (composition, layout, the host's window callbacks).
 */
object RaftImeDiagnostics {
    const val TAG = "SlockImeDiag"

    fun log(message: String) {
        raftLogWarn(TAG, "ime_diag $message")
    }

    // Labels of the RaftBackHandlers registered (enabled) right now, in registration order: the
    // last one is the newest, the first Back goes to.
    private val backHandlerLabels = ArrayList<String>()

    internal fun backHandlerRegistered(label: String) {
        backHandlerLabels += label
    }

    internal fun backHandlerDisposed(label: String) {
        val index = backHandlerLabels.lastIndexOf(label)
        if (index >= 0) backHandlerLabels.removeAt(index)
    }

    /** The newest registered RaftBackHandler labels, oldest first (`a>b>c`), or `none`. */
    fun backHandlerLabelsSummary(): String =
        if (backHandlerLabels.isEmpty()) {
            "none"
        } else {
            val shown = backHandlerLabels.takeLast(4).joinToString(">")
            if (backHandlerLabels.size > 4) "${backHandlerLabels.size - 4}+>$shown" else shown
        }

    /** One thread composer's layout memory for [onComposerLayout] (one per composer modifier). */
    internal class ComposerProbe {
        val id: Int = nextComposerProbeId++
        var lastKeyboardPx: Int = -1
    }

    private var nextComposerProbeId = 1

    // What a thread composer laid itself out with last (raftThreadComposerLiveKeyboardPadding):
    // written in its layout pass, read by the focus lines.
    private var composerId: Int = -1
    private var composerKeyboardPx: Int = -1
    private var composerBottomPx: Int = -1
    private var composerHostImePx: Int = -1
    private var composerHostActive: Boolean? = null
    private var composerHostAnimationRunning: Boolean? = null

    internal fun composerSummary(): String =
        "composer=$composerId composerKeyboardPx=$composerKeyboardPx composerBottomPx=$composerBottomPx " +
            "hostImePx=$composerHostImePx hostActive=${composerHostActive ?: "null"} " +
            "hostAnimRunning=${composerHostAnimationRunning ?: "null"}"

    /**
     * Called from a composer's layout pass (every IME frame): plain field writes, and a line only
     * when that composer's keyboard lift opens or closes.
     */
    internal fun onComposerLayout(
        probe: ComposerProbe,
        keyboardPx: Int,
        bottomPx: Int,
        host: RaftHostImeInsets?,
    ) {
        val previous = probe.lastKeyboardPx
        probe.lastKeyboardPx = keyboardPx
        composerId = probe.id
        composerKeyboardPx = keyboardPx
        composerBottomPx = bottomPx
        composerHostImePx = host?.effectiveImeBottomPx ?: -1
        composerHostActive = host?.active
        composerHostAnimationRunning = host?.effectiveImeAnimationRunning
        if (previous < 0) {
            log("composer_layout_first ${composerSummary()}")
        } else if ((previous > 0) != (keyboardPx > 0)) {
            log("composer_lift ${if (keyboardPx > 0) "opened" else "closed"} ${composerSummary()}")
        }
    }
}

/** How long after the composer gains focus [raftImeDiagComposerFocus] samples it again: past a keyboard's slide. */
private const val RaftImeDiagComposerSettleSampleMillis = 1_000L

/**
 * dm:@artin:#236: a line when the thread composer gains or loses focus, with what it is laid out
 * with ([RaftImeDiagnostics.composerSummary]), and one more a second after it gained focus, once
 * the keyboard has settled: a composer still at the bottom there shows which value held it.
 */
@Composable
internal fun Modifier.raftImeDiagComposerFocus(): Modifier {
    val scope = rememberCoroutineScope()
    val memory = remember { RaftImeDiagComposerFocusMemory() }
    return this.onFocusChanged { focusState ->
        val focused = focusState.hasFocus
        if (memory.focused == focused) return@onFocusChanged
        val first = memory.focused == null
        memory.focused = focused
        if (first && !focused) return@onFocusChanged
        RaftImeDiagnostics.log("composer_focus focused=$focused ${RaftImeDiagnostics.composerSummary()}")
        memory.settleSample?.cancel()
        memory.settleSample =
            if (focused) {
                scope.launch {
                    delay(RaftImeDiagComposerSettleSampleMillis)
                    RaftImeDiagnostics.log("composer_focus_settled ${RaftImeDiagnostics.composerSummary()}")
                }
            } else {
                null
            }
    }
}

private class RaftImeDiagComposerFocusMemory {
    var focused: Boolean? = null
    var settleSample: Job? = null
}
