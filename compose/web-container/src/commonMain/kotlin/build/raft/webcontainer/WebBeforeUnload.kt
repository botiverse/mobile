package build.raft.webcontainer

/**
 * Maximum time a host waits for a web page's synchronous `beforeunload` check before failing open
 * and closing the panel so an unresponsive or wedged page can never trap the user.
 */
const val WEB_BEFORE_UNLOAD_TIMEOUT_MS: Long = 250L

/**
 * Standard `beforeunload` probe executed in the page's own JavaScript world (`WKContentWorld.pageWorld`
 * on iOS, main frame on Android/Desktop) before closing an embedded web panel.
 *
 * Uses `document.createEvent('BeforeUnloadEvent')` when available so both
 * `window.addEventListener('beforeunload', ...)` (via `preventDefault()` or non-empty `returnValue`)
 * and legacy `window.onbeforeunload = () => '...'` handlers behave per the HTML standard, with a
 * safe `new Event('beforeunload', { cancelable: true })` + `DOMString` `returnValue` fallback.
 *
 * Answers `'1'` when the page requests leaving confirmation (`defaultPrevented` or non-empty
 * `returnValue`), and `'0'` otherwise — failing open to `'0'` on any JS error.
 */
const val WEB_BEFORE_UNLOAD_CHECK_SCRIPT: String =
    "(function(){try{" +
        "var ev;" +
        "if(typeof document!=='undefined'&&typeof document.createEvent==='function'){" +
        "try{ev=document.createEvent('BeforeUnloadEvent');ev.initEvent('beforeunload',false,true);}catch(_){}" +
        "}" +
        "if(!ev&&typeof Event==='function'){" +
        "ev=new Event('beforeunload',{cancelable:true});" +
        "var rv='';" +
        "try{Object.defineProperty(ev,'returnValue',{configurable:true," +
        "get:function(){return rv;}," +
        "set:function(v){rv=v==null?'':String(v);}" +
        "});}catch(_){}" +
        "}" +
        "if(!ev||typeof window==='undefined'||typeof window.dispatchEvent!=='function')return '0';" +
        "var dispatched=window.dispatchEvent(ev);" +
        "var prevented=!dispatched||!!ev.defaultPrevented;" +
        "var hasReturnValue=typeof ev.returnValue==='string'&&ev.returnValue.length>0;" +
        "return (prevented||hasReturnValue)?'1':'0';" +
        "}catch(_){return '0';}})()"

/**
 * Decodes the raw result of [WEB_BEFORE_UNLOAD_CHECK_SCRIPT] from any WebView engine (`"\"1\""`,
 * `"1"`, `"\"0\""`, `"0"`, `null`, etc.). Fails open (`false`) for any unreadable or error value.
 */
fun decodeWebBeforeUnloadResult(raw: String?): Boolean =
    raw?.trim()?.removeSurrounding("\"") == "1"

/**
 * Single-shot settlement token for an in-flight `beforeunload` check.
 *
 * Guarantees [onResult] executes strictly once across WebView completion, fail-open rejection,
 * renderer death, navigation, or host timeout. Platform hosts must invoke [settle] on their
 * UI/main thread (Android main looper, iOS main queue, Desktop EDT).
 */
class WebBeforeUnloadCheck(
    private val onResult: (shouldPrompt: Boolean) -> Unit,
) {
    private val lock = createWebContainerLock()
    private var settled: Boolean = false

    val isSettled: Boolean
        get() = lock.withLock { settled }

    /** Settles this check once with [shouldPrompt]. Returns `true` only for the winning caller. */
    fun settle(shouldPrompt: Boolean): Boolean {
        val won =
            lock.withLock {
                if (settled) {
                    false
                } else {
                    settled = true
                    true
                }
            }
        if (!won) return false
        onResult(shouldPrompt)
        return true
    }
}
