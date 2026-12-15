package build.raft.webcontainer

import platform.Foundation.NSTimer
import platform.WebKit.WKWebView

/**
 * Non-null empty completion block for iOS 15+ `WKWebView` media APIs.
 *
 * Incident #proj-mobile:#672 (1.40.0 / 14000004, Hands b8b1588b & 34fa6163):
 * Although `WKWebView.h` annotates `completionHandler` as `_Nullable`, iOS 18.2 WebKit's
 * `-[WKWebView closeAllMediaPresentationsWithCompletionHandler:]` invokes the wrapped block inside
 * `CallbackAggregator`'s destructor without checking for `nil`, crashing with `SIGSEGV` ~750 ms
 * after any WebView is parked (including silent background `raft-app-warm` prewarm). Always pass a
 * non-capturing non-null block to `setAllMediaPlaybackSuspended`,
 * `pauseAllMediaPlaybackWithCompletionHandler`, and `closeAllMediaPresentationsWithCompletionHandler`.
 */
private val NoOpWebKitMediaCompletion: () -> Unit = {}

/**
 * iOS side of [WebMediaSilenceGate], one per host. A silenced page's media is suspended at once
 * (`setAllMediaPlaybackSuspended(true)`, iOS 15: "neither the user nor the webpage can resume
 * playback" until lifted; every frame) and, still silenced [WEB_MEDIA_PAUSE_GRACE_MS] later, paused
 * (`pauseAllMediaPlayback`) with fullscreen / picture-in-picture closed (`closeAllMediaPresentations`),
 * so lifting the suspension plays nothing. Main thread only.
 *
 * Going to the background silences the page too, so a picture-in-picture video the page started
 * is closed when the app leaves the screen. By design: none of our web surfaces offers background
 * playback (no media session, no system controls), and a PiP window would keep the page's sound
 * going after it was closed or left.
 */
class WebMediaSilencerIos {
    private val gate = WebMediaSilenceGate()
    private var pendingPause: NSTimer? = null

    val silenced: Boolean get() = gate.silenced

    fun sync(webView: WKWebView, shouldSilence: Boolean) {
        when (gate.sync(shouldSilence)) {
            WebMediaSilenceTransition.Silence -> {
                webView.setAllMediaPlaybackSuspended(true, NoOpWebKitMediaCompletion)
                cancelPendingPause()
                pendingPause =
                    NSTimer.scheduledTimerWithTimeInterval(WEB_MEDIA_PAUSE_GRACE_MS / 1_000.0, repeats = false) { _ ->
                        pendingPause = null
                        if (gate.silenced) {
                            webView.pauseAllMediaPlaybackWithCompletionHandler(NoOpWebKitMediaCompletion)
                            webView.closeAllMediaPresentationsWithCompletionHandler(NoOpWebKitMediaCompletion)
                        }
                    }
            }
            WebMediaSilenceTransition.Unsilence -> {
                cancelPendingPause()
                webView.setAllMediaPlaybackSuspended(false, NoOpWebKitMediaCompletion)
            }
            null -> Unit
        }
    }

    /** The host's WebView is gone (disposed or rebuilt): forget the state, run nothing. */
    fun reset() {
        cancelPendingPause()
        gate.reset()
    }

    private fun cancelPendingPause() {
        pendingPause?.invalidate()
        pendingPause = null
    }
}
