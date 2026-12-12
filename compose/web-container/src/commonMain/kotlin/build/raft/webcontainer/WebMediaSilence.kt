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
 *   [WEB_MEDIA_PAUSE_SCRIPT], top document and same-origin frames, and, where the host registered
 *   [WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT] for a frame's origin (the Artifact content frame), that
 *   cross-origin frame too, via [WEB_MEDIA_PAUSE_FRAMES_SCRIPT]; iOS `pauseAllMediaPlayback`, all
 *   frames, with fullscreen and picture-in-picture closed). The grace keeps a hand-over that parks
 *   and takes the same WebView at once (the viewer into the floating mini window and back) playing
 *   as it was.
 * - On iOS, going to the background is "off screen" too, so a page's picture-in-picture video is
 *   closed with it (by design: no web surface of ours offers background playback).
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

/** The one message [WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT] acts on: `{type: WEB_MEDIA_PAUSE_MESSAGE_TYPE}`. */
const val WEB_MEDIA_PAUSE_MESSAGE_TYPE: String = "raft:pause-media"

/**
 * [WEB_MEDIA_PAUSE_SCRIPT], then the pause request posted into every frame of the page at any
 * depth (`window.frames`, which a cross-origin frame exposes too), for the frames whose origin the
 * host registered [WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT] for (Android: the Artifact's
 * cross-origin content frame, which the page's script cannot reach and `setAudioMuted` only
 * mutes). A frame without the listener sees one `message` event it does not know.
 */
const val WEB_MEDIA_PAUSE_FRAMES_SCRIPT: String =
    WEB_MEDIA_PAUSE_SCRIPT +
        "(function(){function q(w,n){if(n>8)return;var f;try{f=w.frames;}catch(e){return;}" +
        "for(var i=0;i<f.length;i++){var c=null;try{c=f[i];}catch(e){}if(!c)continue;" +
        "try{c.postMessage({type:'$WEB_MEDIA_PAUSE_MESSAGE_TYPE'},'*');}catch(e){}q(c,n+1);}}" +
        "try{q(window,0);}catch(e){}})();"

/**
 * Document-start script for a sub-frame (Android `WebViewCompat.addDocumentStartJavaScript` runs it
 * in every frame, cross-origin ones included, whose origin matches its rules): on a
 * [WEB_MEDIA_PAUSE_MESSAGE_TYPE] message posted by its parent or by the top window (which posts
 * into frames at every depth, [WEB_MEDIA_PAUSE_FRAMES_SCRIPT]), the frame pauses its own playing
 * `<audio>`/`<video>`. Nothing else: it does nothing in a top-level document, ignores every other
 * message and sender, answers nothing, never plays, lets the event reach the page as usual, and
 * never throws.
 */
const val WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT: String =
    "(function(){try{if(window.top===window)return;" +
        "window.addEventListener('message',function(e){try{" +
        "if(e.source!==window.parent&&e.source!==window.top)return;" +
        "var d=e.data;if(!d||typeof d!=='object'||d.type!=='$WEB_MEDIA_PAUSE_MESSAGE_TYPE')return;" +
        "var m=document.querySelectorAll('audio,video');" +
        "for(var i=0;i<m.length;i++){try{if(!m[i].paused)m[i].pause();}catch(x){}}" +
        "}catch(x){}},true);}catch(e){}})();"

private val webMediaFrameHostPattern = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

/**
 * `addDocumentStartJavaScript` origin rules for [WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT] from a
 * page's frame hosts (`RaftWebViewConfig.frameHosts`, e.g. the Artifact content domain): each host
 * and its subdomains, https only (`https://host`, and the same with a `*.` wildcard before the
 * host). A host that is not a plain dotted hostname (scheme, port, path, wildcard, a single label)
 * is skipped. (No literal wildcard origin here: a slash-star in a KDoc opens a nested comment.)
 */
fun webMediaFramePauseListenerOriginRules(frameHosts: Set<String>): Set<String> =
    frameHosts
        .map { it.trim().lowercase() }
        .filter(webMediaFrameHostPattern::matches)
        .flatMap { host -> listOf("https://$host", "https://*.$host") }
        .toSet()
