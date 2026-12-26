package build.raft.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.webcontainer.WEB_BEFORE_UNLOAD_TIMEOUT_MS
import build.raft.webcontainer.WebBeforeUnloadCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Phase of the in-app web panel's pre-close standard `beforeunload` check. */
internal enum class RaftMobileWebPanelBeforeUnloadPhase {
    Idle,
    Checking,
    ConfirmingLeave,
}

/**
 * Pure gate deciding whether closing [RaftMobileWebPanelBrowserBody] should first run a standard
 * `beforeunload` check in the active WebView.
 *
 * Returns `false` (close immediately with zero JS wait) when the panel is already closing, hidden,
 * has no valid launch URL, has not attached or rendered/committed a document yet, or is currently
 * covered by a load-error or sign-in overlay.
 */
internal fun canCheckRaftMobileWebPanelBeforeUnload(
    closing: Boolean,
    pageVisible: Boolean,
    hasLaunchUrl: Boolean,
    webViewAttachReady: Boolean,
    hasCommittedDocument: Boolean,
    hasVisualCommit: Boolean,
    hasLoadError: Boolean,
    hasDeclinedSignIn: Boolean,
    isSignInResolving: Boolean,
): Boolean =
    !closing &&
        pageVisible &&
        hasLaunchUrl &&
        webViewAttachReady &&
        (hasCommittedDocument || hasVisualCommit) &&
        !hasLoadError &&
        !hasDeclinedSignIn &&
        !isSignInResolving

/**
 * Whether [RaftMobileWebPanelBrowserBody] takes iOS interactive back-swipe gestures at its root
 * history entry (`canGoBack == false`) so swiping right runs the standard `beforeunload` check
 * before popping the page.
 *
 * - Split side-column (`inColumn == true`) never takes app back-swipe.
 * - While `canGoBack == true`, `RaftBlockBackSwipe` owns the swipe so `WKWebView` navigates web
 *   history natively.
 * - Uncommitted/errored/closing pages (`canCheckBeforeUnload == false`) keep native interactive pop.
 */
internal fun raftMobileWebPanelTakesBackSwipe(
    inColumn: Boolean,
    pageVisible: Boolean,
    canGoBack: Boolean,
    canCheckBeforeUnload: Boolean,
): Boolean = !inColumn && pageVisible && !canGoBack && canCheckBeforeUnload

/**
 * Coordinates the standard `beforeunload` close guard for [RaftMobileWebPanelBrowserBody]
 * (`#proj-mobile:#759`):
 * - Dispatches a standard `beforeunload` event into the active WebView before closing (`←` / system
 *   Back / iOS back-swipe at `canGoBack == false`, compact/column `×`, and overflow `"Close page"`).
 * - Transitions to [RaftMobileWebPanelBeforeUnloadPhase.ConfirmingLeave] when the page asks to
 *   stay (`defaultPrevented` or non-empty `returnValue`), presenting Raft's Leave/Stay dialog.
 * - Fails open and closes immediately whenever the page does not object, scripts/controller are
 *   unavailable, evaluation throws, the content process dies, load fails mid-check, or [timeoutMs]
 *   (default 250ms) elapses with no reply — never trapping the user.
 */
@Stable
internal class RaftMobileWebPanelBeforeUnloadCoordinator(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = WEB_BEFORE_UNLOAD_TIMEOUT_MS,
    private val dispatchCheck: (WebBeforeUnloadCheck) -> Boolean,
    private val onCloseConfirmed: () -> Unit,
) {
    var phase: RaftMobileWebPanelBeforeUnloadPhase by mutableStateOf(RaftMobileWebPanelBeforeUnloadPhase.Idle)
        private set

    val isChecking: Boolean
        get() = phase == RaftMobileWebPanelBeforeUnloadPhase.Checking

    val isConfirmingLeave: Boolean
        get() = phase == RaftMobileWebPanelBeforeUnloadPhase.ConfirmingLeave

    val isBusyOrPrompting: Boolean
        get() = phase != RaftMobileWebPanelBeforeUnloadPhase.Idle

    private var activeCheckId: Long = 0L
    private var activeCheck: WebBeforeUnloadCheck? = null
    private var startedLoadGeneration: Int? = null
    private var timeoutJob: Job? = null

    /**
     * Requests closing the panel. Runs the standard `beforeunload` check when [canCheck] is true;
     * otherwise closes immediately. Repeated calls while a check or dialog is already active are
     * ignored so `beforeunload` is never dispatched twice in parallel.
     */
    fun requestClose(
        canCheck: Boolean,
        loadGeneration: Int = 0,
    ) {
        if (phase != RaftMobileWebPanelBeforeUnloadPhase.Idle) return
        if (!canCheck) {
            onCloseConfirmed()
            return
        }
        val checkId = activeCheckId + 1L
        activeCheckId = checkId
        startedLoadGeneration = loadGeneration
        phase = RaftMobileWebPanelBeforeUnloadPhase.Checking
        val check = WebBeforeUnloadCheck { shouldPrompt -> handleSettled(checkId, shouldPrompt) }
        activeCheck = check
        val accepted = runCatching { dispatchCheck(check) }.getOrDefault(false)
        if (!accepted && !check.isSettled) {
            check.settle(false)
            return
        }
        if (activeCheckId == checkId && phase == RaftMobileWebPanelBeforeUnloadPhase.Checking && !check.isSettled) {
            timeoutJob?.cancel()
            timeoutJob =
                scope.launch {
                    delay(timeoutMs)
                    check.settle(false)
                }
        }
    }

    /** User confirmed "Leave" in the confirmation dialog: close the panel once. */
    fun confirmLeave() {
        if (phase != RaftMobileWebPanelBeforeUnloadPhase.ConfirmingLeave) return
        invalidateActiveCheck()
        phase = RaftMobileWebPanelBeforeUnloadPhase.Idle
        onCloseConfirmed()
    }

    /** User chose "Stay" (or dismissed the dialog): keep the panel open and reset to idle. */
    fun stay() {
        invalidateActiveCheck()
        if (phase != RaftMobileWebPanelBeforeUnloadPhase.Idle) {
            phase = RaftMobileWebPanelBeforeUnloadPhase.Idle
        }
    }

    /**
     * WebView content/render process died: fail open immediately if a close check is in flight, or
     * dismiss a stale confirmation dialog because the page is being rebuilt.
     */
    fun onContentProcessGone() {
        failOpenIfCheckingOrDismiss()
    }

    /**
     * Main-frame load failed: fail open immediately if the user already tapped Close (so the tap
     * is never swallowed), or dismiss a stale confirmation dialog so the error screen can show.
     */
    fun onLoadFailed() {
        failOpenIfCheckingOrDismiss()
    }

    /**
     * A document committed in the WebView. Dismisses any stale check or dialog when this commit
     * belongs to a newer navigation ([loadGeneration] changed since check start) or follows an
     * earlier committed document ([hadCommittedBefore]); preserves the active prompt if this is
     * only the late first `onLoadCommit` for the same visually committed document.
     */
    fun onDocumentNavigated(
        hadCommittedBefore: Boolean = true,
        loadGeneration: Int = 0,
    ) {
        if (phase == RaftMobileWebPanelBeforeUnloadPhase.Idle) return
        val startedGen = startedLoadGeneration
        val isNewDocument = hadCommittedBefore || (startedGen != null && loadGeneration != startedGen)
        if (isNewDocument) {
            stay()
        }
    }

    /** Host became hidden, covered by another overlay, closing, or disposed: abort without closing. */
    fun onHostHiddenOrDisposed() {
        if (phase != RaftMobileWebPanelBeforeUnloadPhase.Idle) {
            stay()
        }
    }

    private fun failOpenIfCheckingOrDismiss() {
        when (phase) {
            RaftMobileWebPanelBeforeUnloadPhase.Checking -> {
                val check = activeCheck
                if (check != null && !check.isSettled) {
                    check.settle(false)
                } else {
                    stay()
                }
            }
            RaftMobileWebPanelBeforeUnloadPhase.ConfirmingLeave -> stay()
            RaftMobileWebPanelBeforeUnloadPhase.Idle -> Unit
        }
    }

    private fun handleSettled(checkId: Long, shouldPrompt: Boolean) {
        if (activeCheckId != checkId || phase != RaftMobileWebPanelBeforeUnloadPhase.Checking) return
        timeoutJob?.cancel()
        timeoutJob = null
        activeCheck = null
        if (shouldPrompt) {
            phase = RaftMobileWebPanelBeforeUnloadPhase.ConfirmingLeave
        } else {
            startedLoadGeneration = null
            phase = RaftMobileWebPanelBeforeUnloadPhase.Idle
            onCloseConfirmed()
        }
    }

    private fun invalidateActiveCheck() {
        activeCheckId += 1L
        timeoutJob?.cancel()
        timeoutJob = null
        activeCheck = null
        startedLoadGeneration = null
    }
}
