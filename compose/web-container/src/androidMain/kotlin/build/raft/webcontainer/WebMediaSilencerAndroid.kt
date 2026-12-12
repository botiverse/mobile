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
 *
 * [pauseScript]: [WEB_MEDIA_PAUSE_SCRIPT] (top document and same-origin frames), or
 * [WEB_MEDIA_PAUSE_FRAMES_SCRIPT] for a host that registered [WebMediaFramePauseListenerAndroid]
 * (its cross-origin frames pause their own media too).
 */
class WebMediaSilencerAndroid(
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val pauseScript: () -> String = { WEB_MEDIA_PAUSE_SCRIPT },
) {
    private val gate = WebMediaSilenceGate()
    private var pendingPause: Runnable? = null

    val silenced: Boolean get() = gate.silenced

    /**
     * Silences [webView] when [shouldSilence], or lets it be heard again. [pageLoaded] is read when
     * the grace ends: only a loaded page with scripts on runs the pause script.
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
                            runCatching { runPauseScript(webView, pauseScript()) }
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

        private val evaluatePauseScript: (WebView, String) -> Unit = { view, script ->
            view.evaluateJavascript(script, null)
        }

        /** Native mute; tests replace it (Robolectric has no WebView provider for `MUTE_AUDIO`) and call [resetTestHooks]. */
        var setAudioMuted: (WebView, Boolean) -> Unit = nativeSetAudioMuted

        /** Runs the pause script in the page's top document; tests replace it to count runs. */
        var runPauseScript: (WebView, String) -> Unit = evaluatePauseScript

        fun resetTestHooks() {
            setAudioMuted = nativeSetAudioMuted
            runPauseScript = evaluatePauseScript
        }
    }
}

/**
 * #222 follow-up: `setAudioMuted` only mutes the Artifact's cross-origin content frame, which the
 * top document's [WEB_MEDIA_PAUSE_SCRIPT] cannot reach: it kept playing muted (battery, CPU) and
 * was heard mid-song on a reopen. This registers [WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT] at
 * document start for the frame origins [webMediaFramePauseListenerOriginRules] gives, so each such
 * frame pauses its own media when [WEB_MEDIA_PAUSE_FRAMES_SCRIPT] posts the request. One per host
 * view; main thread only. Registered scripts apply to documents loaded after [sync].
 */
class WebMediaFramePauseListenerAndroid {
    private var installedOn: WebView? = null
    private var installedRules: Set<String> = emptySet()
    private var remove: (() -> Unit)? = null

    /** Whether [webView] has the listener (some frames will pause their own media). */
    fun isInstalledOn(webView: WebView?): Boolean = webView != null && installedOn === webView

    /**
     * Registers the listener on [webView] for [frameHosts] (nothing when [enabled] is false, e.g.
     * scripts off, or no valid host), replacing what was registered for another view or rules.
     */
    fun sync(webView: WebView?, frameHosts: Set<String>, enabled: Boolean) {
        val rules = if (enabled && webView != null) webMediaFramePauseListenerOriginRules(frameHosts) else emptySet()
        if (rules.isNotEmpty() && installedOn === webView && installedRules == rules) return
        clear()
        if (rules.isEmpty() || webView == null) return
        val remover = runCatching { install(webView, rules) }.getOrNull() ?: return
        installedOn = webView
        installedRules = rules
        remove = remover
    }

    /** Unregisters the listener (the view is being destroyed or rebuilt, or scripts went off). */
    fun clear() {
        val remover = remove
        remove = null
        installedOn = null
        installedRules = emptySet()
        runCatching { remover?.invoke() }
    }

    companion object {
        private val nativeInstall: (WebView, Set<String>) -> (() -> Unit)? = { view, rules ->
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val handler = WebViewCompat.addDocumentStartJavaScript(view, WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT, rules)
                val removeScript: () -> Unit = { handler.remove() }
                removeScript
            } else {
                null
            }
        }

        /**
         * Registers the script and returns how to remove it, or null when the WebView cannot run
         * document-start scripts; tests replace it (Robolectric has no WebView provider) and call
         * [resetTestHooks].
         */
        var install: (WebView, Set<String>) -> (() -> Unit)? = nativeInstall

        fun resetTestHooks() {
            install = nativeInstall
        }
    }
}
