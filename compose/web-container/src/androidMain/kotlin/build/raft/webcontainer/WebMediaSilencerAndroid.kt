package build.raft.webcontainer

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Android side of [WebMediaSilenceGate], one per host view. `WebView.onPause()` does not pause
 * media (its docs: "does not pause JavaScript"; audio keeps playing), so a silenced page is muted
 * with `WebViewCompat.setAudioMuted` (androidx.webkit 1.11+, `MUTE_AUDIO`) at once, which covers
 * every frame, and its media is paused by [WEB_MEDIA_PAUSE_SCRIPT] once it stayed silenced for
 * [WEB_MEDIA_PAUSE_GRACE_MS]. Main thread only.
 */
class WebMediaSilencerAndroid(
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private val gate = WebMediaSilenceGate()
    private var pendingPause: Runnable? = null

    val silenced: Boolean get() = gate.silenced

    /**
     * Silences [webView] when [shouldSilence], or lets it be heard again. [pageLoaded] is read when
     * the grace ends: only a loaded page with scripts on runs [WEB_MEDIA_PAUSE_SCRIPT].
     */
    fun sync(webView: WebView, shouldSilence: Boolean, pageLoaded: () -> Boolean) {
        when (gate.sync(shouldSilence)) {
            WebMediaSilenceTransition.Silence -> {
                runCatching { setAudioMuted(webView, true) }
                cancelPendingPause()
                val pause =
                    Runnable {
                        pendingPause = null
                        if (gate.silenced && pageLoaded()) {
                            runCatching { runPauseScript(webView) }
                        }
                    }
                pendingPause = pause
                handler.postDelayed(pause, WEB_MEDIA_PAUSE_GRACE_MS)
            }
            WebMediaSilenceTransition.Unsilence -> {
                cancelPendingPause()
                runCatching { setAudioMuted(webView, false) }
            }
            null -> Unit
        }
    }

    /** The host's WebView is gone (destroyed or rebuilt): forget the state, run nothing. */
    fun reset() {
        cancelPendingPause()
        gate.reset()
    }

    private fun cancelPendingPause() {
        pendingPause?.let(handler::removeCallbacks)
        pendingPause = null
    }

    companion object {
        private val nativeSetAudioMuted: (WebView, Boolean) -> Unit = { view, muted ->
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                WebViewCompat.setAudioMuted(view, muted)
            }
        }

        private val evaluatePauseScript: (WebView) -> Unit = { view ->
            view.evaluateJavascript(WEB_MEDIA_PAUSE_SCRIPT, null)
        }

        /** Native mute; tests replace it (Robolectric has no WebView provider for `MUTE_AUDIO`) and call [resetTestHooks]. */
        var setAudioMuted: (WebView, Boolean) -> Unit = nativeSetAudioMuted

        /** Runs [WEB_MEDIA_PAUSE_SCRIPT] in the page; tests replace it to count runs. */
        var runPauseScript: (WebView) -> Unit = evaluatePauseScript

        fun resetTestHooks() {
            setAudioMuted = nativeSetAudioMuted
            runPauseScript = evaluatePauseScript
        }
    }
}
