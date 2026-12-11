package build.raft.app

import kotlin.math.abs

/**
 * Desktop Mode's fit on iOS (1.40.0, iPad Artifact column report): the zoom at which a page laid out [desktopCssWidth]
 * CSS px wide (`width=1280`, [RaftFilePreviewDesktopViewportWidth]) fills a WKWebView [viewWidthPt] points wide, edge
 * to edge. The width is the WebView's own bounds: in the wide layout's Artifact column that is the column, never the
 * window. Null when there is nothing to fit (no width yet, or a view already as wide as the desktop width).
 *
 * WebKit alone did not keep this: on an iPad (column 633 / 730 pt) the page settled about 10% above it with the
 * scroll at its right end, so its left 110-140 CSS px were off screen and `visualViewport.width` (view / zoom) stayed
 * under `documentElement.clientWidth` (1280), which makes the page's popovers (Share, ⋯) close themselves as hidden.
 */
internal fun raftWebViewDesktopFitZoom(
    viewWidthPt: Double,
    desktopCssWidth: Int = RaftFilePreviewDesktopViewportWidth,
): Double? {
    if (!viewWidthPt.isFinite() || viewWidthPt <= 0.0 || desktopCssWidth <= 0) return null
    val fit = viewWidthPt / desktopCssWidth
    return fit.takeIf { it < 1.0 }
}

/** What [raftWebViewDesktopFitPlan] sets: the scroll view's zoom, then its horizontal offset (its resting left edge). */
internal data class RaftWebViewDesktopFitPlan(
    val zoomScale: Double,
    val offsetX: Double,
    /** The scroll view's minimum zoom must come down to [zoomScale] first (WebKit's floor sat above the fit). */
    val lowersMinimumZoom: Boolean,
)

/**
 * How to bring a Desktop Mode WKWebView back to its fit ([raftWebViewDesktopFitZoom]): the zoom that shows the whole
 * desktop width, and the horizontal offset at its resting left edge (`-adjustedContentInset.left`, so no column of the
 * page is scrolled off either side). Null when it already shows that (within [RAFT_WEBVIEW_VIEWPORT_ZOOM_EPSILON] and
 * [RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON]) or there is nothing to fit. The vertical offset is left as it is.
 */
internal fun raftWebViewDesktopFitPlan(
    viewWidthPt: Double,
    currentZoom: Double,
    offsetX: Double,
    insetLeft: Double,
    minZoom: Double,
    maxZoom: Double,
    desktopCssWidth: Int = RaftFilePreviewDesktopViewportWidth,
): RaftWebViewDesktopFitPlan? {
    val fit = raftWebViewDesktopFitZoom(viewWidthPt, desktopCssWidth) ?: return null
    if (!currentZoom.isFinite() || currentZoom <= 0.0) return null
    val ceiling = if (maxZoom.isFinite() && maxZoom > 0.0) maxZoom else Double.MAX_VALUE
    val zoom = fit.coerceAtMost(ceiling)
    // 0.0 - x, not -x: no negative zero for a view without an inset.
    val restingX = 0.0 - insetLeft
    val zoomOff = abs(currentZoom - zoom) > RAFT_WEBVIEW_VIEWPORT_ZOOM_EPSILON
    val offsetOff = abs(offsetX - restingX) > RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON
    if (!zoomOff && !offsetOff) return null
    return RaftWebViewDesktopFitPlan(
        zoomScale = if (zoomOff) zoom else currentZoom,
        offsetX = restingX,
        lowersMinimumZoom = zoomOff && minZoom.isFinite() && minZoom > zoom + RAFT_WEBVIEW_VIEWPORT_ZOOM_EPSILON / 2,
    )
}

/** When the fit is checked again after a Desktop Mode document finished (seconds; WebKit may settle its scale late). */
internal val RaftWebViewDesktopFitFinishDelaysSeconds: DoubleArray = doubleArrayOf(0.15, 0.8, 2.0)

/** When the fit is checked again after the WebView's width changed (seconds; WebKit relayouts asynchronously). */
internal val RaftWebViewDesktopFitResizeDelaysSeconds: DoubleArray = doubleArrayOf(0.1, 0.5)

/**
 * The page's own view of its viewport, read in Desktop Mode for the diagnostics line (numbers only, no content):
 * `documentElement.clientWidth`, `innerWidth`, and `visualViewport` width / height / offsetLeft / offsetTop / scale.
 */
internal const val RAFT_WEBVIEW_DESKTOP_VIEWPORT_PROBE_SCRIPT: String =
    "(function(){try{var d=document.documentElement,v=window.visualViewport;" +
        "function n(x){return typeof x==='number'&&isFinite(x)?Math.round(x*100)/100:-1;}" +
        "return 'clientWidth='+n(d?d.clientWidth:-1)+' innerWidth='+n(window.innerWidth)+" +
        "' vvWidth='+n(v?v.width:-1)+' vvHeight='+n(v?v.height:-1)+' vvLeft='+n(v?v.offsetLeft:-1)+" +
        "' vvTop='+n(v?v.offsetTop:-1)+' vvScale='+n(v?v.scale:-1);}catch(e){return 'probe=failed';}})()"

/** The page's probe result as logged: only what [RAFT_WEBVIEW_DESKTOP_VIEWPORT_PROBE_SCRIPT] returns, else `probe=none`. */
internal fun raftWebViewDesktopProbeForLog(result: Any?): String {
    val text = (result as? String)?.trim().orEmpty()
    val safe = Regex("^[A-Za-z]+=-?[0-9.]+( [A-Za-z]+=-?[0-9.]+)*$")
    return if (safe.matches(text)) text else if (text == "probe=failed") text else "probe=none"
}
