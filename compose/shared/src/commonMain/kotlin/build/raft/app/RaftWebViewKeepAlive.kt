package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.links.raftComparableHostname
import build.raft.app.thread.RaftMessageLinkProductionHosts
import build.raft.app.thread.key

/**
 * One native WebView kept past its page ([RaftWebViewConfig.keepAliveKey]), so the next page with
 * the same key shows its document at once instead of booting the web app again. Used by the
 * Artifact viewer only; its key carries the web origin, the account and the server
 * ([RaftArtifactViewerScope.keepAliveKey]), so a kept document is never shown to anyone else.
 *
 * A platform without keep-alive (iOS and desktop for now) answers null / false everywhere and
 * every page creates and destroys its own WebView, as before.
 */
internal data class RaftWebViewKeptDocument(
    /** The source the kept WebView was configured with (its [RaftWebViewConfig.url]). */
    val src: String,
    /** The top-level document's URL now (after in-page navigation). */
    val currentUrl: String,
    /** Whether that document finished loading. */
    val loaded: Boolean,
)

/** The document kept under [key], or null (nothing kept, another key, or in use by a page). */
internal expect fun raftWebViewKeptDocument(key: String): RaftWebViewKeptDocument?

/**
 * Runs [script] in the kept top-level document under [key] when it is on [origin] and loaded.
 * Never in a sub-frame. Returns whether it ran.
 */
internal expect fun raftWebViewEvaluateInKept(key: String, origin: String, script: String): Boolean

/** Destroys only the kept WebView parked under [key] (403/404, load error, stale slot). */
internal expect fun raftWebViewKeepAliveDrop(key: String)

/** Whether any healthy kept WebView is currently parked whose key starts with [prefix]. */
internal expect fun raftWebViewKeepAliveHasPrefix(prefix: String): Boolean

/**
 * Makes room for a prewarm in a full multi-slot keep-alive pool: evicts the least-recently parked
 * WebView whose key starts with [prefix] (never one on screen: a shown page's WebView is not
 * parked). Returns the evicted key, or null (pool not full, nothing matched, or no keep-alive:
 * iOS and desktop do nothing).
 */
internal expect fun raftWebViewKeepAliveEvictEldestWithPrefixIfFull(prefix: String): String?

/**
 * Atomically re-keys a healthy parked WebView from [fromKey] to [toKey] without destroying or
 * reloading it (used to promote a prewarm slot to a concrete per-artifact slot).
 */
internal expect fun raftWebViewKeepAlivePromote(fromKey: String, toKey: String): Boolean

/** Destroys every kept WebView (sign-out, an account or server switch, a 403/404). */
internal expect fun raftWebViewKeepAliveClear()

/** Destroys any parked WebView matching [key] (tab closed, evicted, or hibernated). */
internal expect fun raftWebViewKeepAliveEvict(key: String)

/** Hibernates background App WebViews and trims pooled instances under OS memory pressure. */
internal expect fun raftWebViewKeepAliveOnMemoryPressure(critical: Boolean)

/**
 * Origins whose persistent WebView storage holds Raft web auth tokens (the active environment's
 * web origin plus known Raft app hosts). Clearing only these origins preserves third-party site
 * sessions in [InAppBrowserPage].
 */
internal fun raftWebViewAuthOriginsToClear(
    activeWebBaseUrl: String? = RaftSharedStoreRegistry.currentOrNull()?.apiEnvironmentStore?.current()?.webUrl,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Set<String> =
    buildSet {
        activeWebBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::raftWebOriginOf)?.let(::add)
        for (host in RaftMessageLinkProductionHosts) {
            add("https://$host")
        }
        for (rawHost in appHosts) {
            val host = raftComparableHostname(rawHost.trim())
            if (host.isNotEmpty()) add("https://$host")
        }
    }

/**
 * Matches a WebKit `WKWebsiteDataRecord.displayName` (eTLD+1 or host, e.g. `raft.build`) against
 * the set of Raft own hostnames (`app.raft.build`, `staging.raft.build`, etc.).
 */
internal fun raftWebKitDisplayNameMatchesHosts(displayName: String, hosts: Set<String>): Boolean {
    val normalized = displayName.trim().lowercase().trimEnd('.')
    if (normalized.isEmpty()) return false
    return hosts.any { raw ->
        val host = raw.trim().lowercase().trimEnd('.')
        host.isNotEmpty() && (host == normalized || host.endsWith(".$normalized"))
    }
}

/** Logical scope ID shared by Android and iOS isolated third-party WebView storage partitions. */
internal const val RAFT_THIRD_PARTY_STORAGE_SCOPE_ID: String = "raft_third_party"

/**
 * Clears persistent default WebView storage (`localStorage`, cookies, site data), isolated
 * third-party WebView storage (when [origins] is empty on full sign-out / account switch), and
 * drops any kept or spare WebViews, suspending until platform cleanup completes so sign-out or an
 * account switch leaves no Raft auth tokens, Raft App sessions, or third-party site data behind
 * (#proj-workspace:#356 Decision #7, #proj-mobile:#396).
 *
 * Passing [origins] as `emptySet()` (the default) clears both the default store and isolated
 * third-party stores on Android (`WebStorage` + `CookieManager` + `MULTI_PROFILE` third-party
 * profiles) and iOS (`WKWebsiteDataStore.defaultDataStore()` + iOS 17+ named third-party stores).
 */
internal suspend fun raftClearWebViewAuthStorage(
    origins: Set<String> = emptySet(),
) {
    RaftFloatingWindowCoordinator.process.clearAll()
    RaftSharedStoreRegistry.currentOrNull()?.invalidateInstalledAppOriginsCache()
    raftClearPlatformWebViewAuthStorage(origins)
}

internal expect suspend fun raftClearPlatformWebViewAuthStorage(origins: Set<String>)

/**
 * User-initiated Settings › Storage action ("Clear in-app browser cache & cookies",
 * #proj-mobile:#396): closes any active in-app browser panel, drops kept/spare WebViews, and wipes
 * embedded WebView caches, cookies, and isolated third-party site data without touching the native
 * Raft account or local database.
 */
internal suspend fun raftClearInAppBrowserStorage(): Boolean {
    RaftFloatingWindowCoordinator.process.clearAll()
    raftWebViewKeepAliveClear()
    return raftClearPlatformInAppBrowserStorage()
}

internal expect suspend fun raftClearPlatformInAppBrowserStorage(): Boolean

/**
 * Creates and keeps a WebView for [config] (which has a [RaftWebViewConfig.keepAliveKey]) ahead
 * of its page, unless one is kept under that key already. No-op where keep-alive isn't supported.
 */
@Composable
internal expect fun RaftWebViewPrewarmEffect(config: RaftWebViewConfig?)

/** The engine's default page background (opaque white). */
internal const val RAFT_WEB_VIEW_DEFAULT_BACKGROUND_ARGB: Int = -0x1

/**
 * The background a native WebView shows ([RaftWebViewConfig.backgroundArgb]): the app's canvas
 * colour until its first page painted, then the engine's default white (pages without a background
 * of their own read as in a browser), unless [persistAfterPaint] is true (themed first-party
 * surfaces such as the Artifact viewer keep their canvas colour after paint and across theme
 * switches). [placeholderArgb] 0: white throughout.
 */
internal fun raftWebViewBackgroundArgb(
    placeholderArgb: Int,
    painted: Boolean,
    persistAfterPaint: Boolean = false,
): Int =
    if (placeholderArgb == 0 || (painted && !persistAfterPaint)) {
        RAFT_WEB_VIEW_DEFAULT_BACKGROUND_ARGB
    } else {
        placeholderArgb
    }

/**
 * Whether a native WebView is shown (iOS): not while a canvas colour is set ([placeholderArgb] not
 * 0) until it is [revealed] (its first page finished in the app's scheme, or a cap after the
 * commit). Until then it still shows what it had (the spare's blank warm-up document) or the
 * page's first paint before its theme applies; the canvas container shows through instead.
 */
internal fun raftWebViewShownBeforeCommit(placeholderArgb: Int, revealed: Boolean): Boolean =
    revealed || placeholderArgb == 0

/**
 * Read-only probe of the top document's theme: `<prefers dark 1/0>|<root background>|<body background>`
 * (computed colours); '' on error. Nothing of the page's content.
 */
internal const val RaftWebViewPageThemeProbeScript: String =
    "(function(){try{var d=document,g=function(e){return e?getComputedStyle(e).backgroundColor:'';};" +
        "return (matchMedia('(prefers-color-scheme: dark)').matches?'1':'0')+'|'+g(d.documentElement)+'|'+g(d.body);" +
        "}catch(e){return '';}})()"

/** [RaftWebViewPageThemeProbeScript]'s answer. */
internal class RaftWebViewPageTheme(val prefersDark: Boolean, val rootBackground: String, val bodyBackground: String) {
    fun logFields(): String =
        "prefersDark=$prefersDark root=${rootBackground.replace(" ", "")} body=${bodyBackground.replace(" ", "")}"
}

internal fun raftWebViewDecodePageTheme(result: String?): RaftWebViewPageTheme? {
    val parts = result?.split('|') ?: return null
    if (parts.size != 3 || parts[0] !in setOf("0", "1")) return null
    return RaftWebViewPageTheme(parts[0] == "1", parts[1].trim(), parts[2].trim())
}

/** A computed CSS colour paints nothing (`transparent`, alpha 0, or none). */
internal fun raftWebViewCssColorIsTransparent(color: String): Boolean {
    val value = color.replace(" ", "").lowercase()
    if (value.isEmpty() || value == "transparent") return true
    if (!value.startsWith("rgba(")) return false
    val alpha = value.removeSuffix(")").substringAfterLast(',').toDoubleOrNull()
    return alpha == null || alpha == 0.0
}

/**
 * Whether the page paints a background of its own: its body does, or its root does with another
 * colour than [canvasArgb] ([raftWebViewFirstPaintThemeScript]'s, still applied when `load` fires).
 * A page without one goes on white, as in a browser.
 */
internal fun raftWebViewPageHasOwnBackground(theme: RaftWebViewPageTheme, canvasArgb: Int): Boolean {
    if (!raftWebViewCssColorIsTransparent(theme.bodyBackground)) return true
    val root = theme.rootBackground.replace(" ", "").lowercase()
    return !raftWebViewCssColorIsTransparent(root) && root != raftWebViewCssRgb(canvasArgb)
}

/**
 * The one spare WebView a platform keeps for the next page (iOS `RaftIosWebViewSpare`). A spare is
 * handed out only once its own warm-up load has ended ([markReady] with the generation [put]
 * returned): before that its navigation callbacks could still reach the page that took it and
 * look like the page's own load. Main thread only.
 */
internal class RaftWebViewSpareSlot<T : Any>(private val release: (T) -> Unit = {}) {
    private var view: T? = null
    private var ready = false
    private var generation = 0

    val isEmpty: Boolean get() = view == null

    /** Holds [next] (releasing any spare held); returns its generation for [markReady]. */
    fun put(next: T): Int {
        view?.let(release)
        view = next
        ready = false
        generation += 1
        return generation
    }

    /** The warm-up load of the spare of [generation] ended (finished or failed). */
    fun markReady(generation: Int) {
        if (generation == this.generation && view != null) ready = true
    }

    /** The ready spare (now the caller's), or null: none, or still warming up (it stays). */
    fun take(): T? {
        if (!ready) return null
        val taken = view ?: return null
        view = null
        ready = false
        return taken
    }

    /** Releases the spare, ready or not; whether there was one. */
    fun drop(): Boolean {
        val dropped = view ?: return false
        view = null
        ready = false
        generation += 1
        release(dropped)
        return true
    }
}

/**
 * Whether a page's WebView must ignore a navigation callback for [navigationUrl]: on a spare
 * WebView ([usingSpare]) the spare's own blank warm-up document is not the page's load, unless the
 * page's source is itself blank.
 */
internal fun raftWebViewIgnoresSpareBlankNavigation(usingSpare: Boolean, navigationUrl: String?, src: String): Boolean =
    usingSpare && navigationUrl == RAFT_WEB_VIEW_SPARE_BLANK_URL &&
        src.isNotEmpty() && src != RAFT_WEB_VIEW_SPARE_BLANK_URL

internal const val RAFT_WEB_VIEW_SPARE_BLANK_URL = "about:blank"

/**
 * Document-start script for a page shown before its first paint: until the page's own load
 * ends, its root gets the app's canvas colour and colour scheme, so the engine's default white
 * canvas does not flash in dark mode before the page's stylesheet and theme script apply.
 *
 * - The rule is `:where(html)` (zero specificity) in a constructed, adopted stylesheet: any
 *   background or `color-scheme` of the page's own wins, and CSSOM sheets are not inline styles
 *   for a CSP. Without constructable sheets: the root's inline style (CSSOM, not CSP-blocked).
 * - Removed two frames after `load`: from then on the page is what it paints itself (a page that
 *   paints no background is white, as in a browser).
 * - Top-level document only; it reads and sends nothing.
 */
internal fun raftWebViewFirstPaintThemeScript(canvasArgb: Int, dark: Boolean): String {
    val rgb = raftWebViewCssRgb(canvasArgb)
    val scheme = if (dark) "dark" else "light"
    return "(function(){try{if(window.top!==window)return;var d=document,s=null,inl=false;" +
        "try{s=new CSSStyleSheet();s.replaceSync(':where(html){background-color:$rgb;color-scheme:$scheme}');" +
        "d.adoptedStyleSheets=d.adoptedStyleSheets.concat([s]);}catch(e){s=null;var r=d.documentElement;" +
        "if(r){r.style.setProperty('background-color','$rgb');r.style.setProperty('color-scheme','$scheme');inl=true;}}" +
        "function off(){try{if(s){d.adoptedStyleSheets=d.adoptedStyleSheets.filter(function(x){return x!==s;});}" +
        "else if(inl){var r=d.documentElement;r.style.removeProperty('background-color');r.style.removeProperty('color-scheme');}}catch(e){}}" +
        "window.addEventListener('load',function(){requestAnimationFrame(function(){requestAnimationFrame(off);});},{once:true});" +
        "}catch(e){}})();"
}

/**
 * Paints the document a spare WebView already shows (its blank warm-up document, [RAFT_WEB_VIEW_SPARE_BLANK_URL])
 * in the app's canvas colour and scheme. The taking page's request does not replace it until the
 * new document commits (the whole server round trip, ~1 s on a cold start); that blank document
 * was laid out while the spare was opaque, so it showed as a white page in dark mode. Run on the
 * blank document right before the page's own load; the document is discarded with it.
 */
internal fun raftWebViewSpareBlankCanvasScript(canvasArgb: Int, dark: Boolean): String {
    val rgb = raftWebViewCssRgb(canvasArgb)
    val scheme = if (dark) "dark" else "light"
    return "(function(){try{var r=document.documentElement;if(!r)return;" +
        "r.style.setProperty('background-color','$rgb');r.style.setProperty('color-scheme','$scheme');}catch(e){}})();"
}

/** `rgb(r,g,b)` of [argb] (alpha dropped). */
private fun raftWebViewCssRgb(argb: Int): String =
    "rgb(${(argb ushr 16) and 0xFF},${(argb ushr 8) and 0xFF},${argb and 0xFF})"
