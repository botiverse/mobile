package build.raft.webcontainer

/** How long a silenced page stays merely muted before its media is paused ([WebMediaSilenceGate]). */
const val WEB_MEDIA_PAUSE_GRACE_MS: Long = 750L

/**
 * A page's sound goes with the page (#222): a WebView parked for keep-alive (a closed Artifact
 * viewer, an App tab, a prewarm) or off screen (app in the background) must not be heard.
 *
 * The norm in-app web surfaces follow (WeChat mini programs, SFSafariViewController, Custom Tabs):
 * closing the surface stops its media; background audio is an explicit opt-in with system media
 * controls, which none of our web surfaces has. So the host silences the page when it leaves the
 * screen and lets it be heard again when shown, without playing anything for it:
 *
 * - Silence, at once: nothing the page plays can be heard (Android `WebViewCompat.setAudioMuted`,
 *   every frame, cross-origin Artifact content and Web Audio included; iOS
 *   `setAllMediaPlaybackSuspended(true)`).
 * - Still silenced [WEB_MEDIA_PAUSE_GRACE_MS] later: every `<audio>`/`<video>` is paused (Android
 *   [WEB_MEDIA_PAUSE_SCRIPT], top document and same-origin frames; iOS `pauseAllMediaPlayback`,
 *   all frames). The grace keeps a hand-over that parks and takes the same WebView at once (the
 *   viewer into the floating mini window and back) playing as it was.
 * - Unsilence: the mute / suspension is lifted. What was paused stays paused: shown again, the
 *   page plays only what the person starts.
 *
 * [WebMediaSilenceGate] keeps the transitions edge-triggered so each platform host calls its
 * native APIs once per change.
 */
class WebMediaSilenceGate {
    /** True between a [WebMediaSilenceTransition.Silence] and the next [WebMediaSilenceTransition.Unsilence]. */
    var silenced: Boolean = false
        private set

    /** The transition to apply for [shouldSilence], or null when nothing changes. */
    fun sync(shouldSilence: Boolean): WebMediaSilenceTransition? {
        if (shouldSilence == silenced) return null
        silenced = shouldSilence
        return if (shouldSilence) WebMediaSilenceTransition.Silence else WebMediaSilenceTransition.Unsilence
    }

    /** Forgets the state (the host's WebView was destroyed or rebuilt); no transition is applied. */
    fun reset() {
        silenced = false
    }
}

enum class WebMediaSilenceTransition {
    Silence,
    Unsilence,
}

/**
 * Whether a host's page must be silent: parked for keep-alive, or not on a visible window (the app
 * went to the background, the window was hidden). A destroyed host has nothing to silence.
 */
fun webMediaShouldSilence(
    destroyed: Boolean,
    parkedForKeepAlive: Boolean,
    onVisibleWindow: Boolean,
): Boolean = !destroyed && (parkedForKeepAlive || !onVisibleWindow)

/**
 * Pauses every playing `<audio>`/`<video>` in the document and in its same-origin frames
 * (cross-origin frames are out of reach of the page; the native mute covers them). Never starts
 * anything and never throws.
 */
const val WEB_MEDIA_PAUSE_SCRIPT: String =
    "(function(){function p(d,n){if(!d||n>8)return;try{var m=d.querySelectorAll('audio,video');" +
        "for(var i=0;i<m.length;i++){try{if(!m[i].paused)m[i].pause();}catch(e){}}" +
        "var f=d.querySelectorAll('iframe,frame');for(var j=0;j<f.length;j++){var c=null;" +
        "try{c=f[j].contentDocument;}catch(e){}if(c)p(c,n+1);}}catch(e){}}p(document,0);})();"
