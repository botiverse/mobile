package build.raft.webcontainer

import platform.Foundation.NSTimer
import platform.WebKit.WKWebView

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
                webView.setAllMediaPlaybackSuspended(true, null)
                cancelPendingPause()
                pendingPause =
                    NSTimer.scheduledTimerWithTimeInterval(WEB_MEDIA_PAUSE_GRACE_MS / 1_000.0, repeats = false) { _ ->
                        pendingPause = null
                        if (gate.silenced) {
                            webView.pauseAllMediaPlaybackWithCompletionHandler(null)
                            webView.closeAllMediaPresentationsWithCompletionHandler(null)
                        }
                    }
            }
            WebMediaSilenceTransition.Unsilence -> {
                cancelPendingPause()
                webView.setAllMediaPlaybackSuspended(false, null)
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
