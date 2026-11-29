package build.raft.app

import kotlin.math.abs

/**
 * #proj-workspace:#482: where a zoomable page was (pinch-zoom scale and pan offset of the WebView's
 * own scroll view) when its web content process was reclaimed, so the page rebuilt and reloaded at
 * the same address comes back there instead of at its start. Offsets and sizes are in points, as the
 * scroll view reports them; [contentWidth]/[contentHeight] are at [zoomScale].
 */
internal data class RaftWebViewViewportSample(
    val zoomScale: Double,
    val offsetX: Double,
    val offsetY: Double,
    val contentWidth: Double,
    val contentHeight: Double,
    val viewportWidth: Double,
    val viewportHeight: Double,
    val insetTop: Double = 0.0,
    val insetLeft: Double = 0.0,
    val insetBottom: Double = 0.0,
    val insetRight: Double = 0.0,
) {
    val isValid: Boolean
        get() =
            zoomScale.isFinite() && zoomScale > 0.0 &&
                offsetX.isFinite() && offsetY.isFinite() &&
                contentWidth.isFinite() && contentHeight.isFinite() &&
                viewportWidth.isFinite() && viewportWidth > 0.0 &&
                viewportHeight.isFinite() && viewportHeight > 0.0

    /** Zoomed in or out, or panned away from the resting top-left: worth bringing back. */
    val isWorthRestoring: Boolean
        get() =
            isValid &&
                (
                    abs(zoomScale - 1.0) > RAFT_WEBVIEW_VIEWPORT_ZOOM_EPSILON ||
                        abs(offsetX + insetLeft) > RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON ||
                        abs(offsetY + insetTop) > RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON
                    )

    /** Compact log fields (`zoom=2.75 offset=120x300 content=1180x2400 viewport=390x844`). */
    fun logFields(prefix: String = ""): String =
        "${prefix}zoom=${zoomScale.forViewportLog()} ${prefix}offset=${offsetX.forViewportLog()}x${offsetY.forViewportLog()} " +
            "${prefix}content=${contentWidth.forViewportLog()}x${contentHeight.forViewportLog()} " +
            "${prefix}viewport=${viewportWidth.forViewportLog()}x${viewportHeight.forViewportLog()}"
}

internal const val RAFT_WEBVIEW_VIEWPORT_ZOOM_EPSILON: Double = 0.01
internal const val RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON: Double = 1.0

/**
 * Seconds after the restored page finished at which its viewport is (re)applied: the page may still
 * be laying out (a React app renders after `load`), so an offset its content cannot reach yet is
 * tried again until it can, and applied clamped at the last step.
 */
internal val RaftWebViewViewportRestoreDelaysSeconds: DoubleArray = doubleArrayOf(0.0, 0.3, 0.8, 1.6, 3.0)

/**
 * Which sample to bring back after the process was gone: the one read at the kill when the scroll
 * view still held the page's viewport, else the last one polled while the page was up (WebKit may
 * reset the scroll view's zoom and offset before it reports the termination). Null: nothing to restore.
 */
internal fun raftWebViewViewportPickRestoreSample(
    atKill: RaftWebViewViewportSample?,
    lastPolled: RaftWebViewViewportSample?,
): RaftWebViewViewportSample? =
    when {
        atKill?.isWorthRestoring == true -> atKill
        lastPolled?.isWorthRestoring == true -> lastPolled
        else -> null
    }

/** What one restore step sets on the scroll view. [complete]: the wanted offset fits the content now. */
internal data class RaftWebViewViewportRestorePlan(
    val zoomScale: Double,
    val offsetX: Double,
    val offsetY: Double,
    val complete: Boolean,
)

/**
 * One restore step for [wanted] onto the rebuilt page, whose scroll view is at [currentZoom] with
 * [currentContentWidth]x[currentContentHeight] content (at [currentZoom]), [viewportWidth]x
 * [viewportHeight] bounds and the given insets. The zoom is clamped to the scroll view's own
 * [minZoom]..[maxZoom] (the page's limits; no cap of ours), the offset to what the content at that
 * zoom can scroll to. Null when the inputs are unusable.
 */
internal fun raftWebViewViewportRestorePlan(
    wanted: RaftWebViewViewportSample,
    currentZoom: Double,
    currentContentWidth: Double,
    currentContentHeight: Double,
    viewportWidth: Double,
    viewportHeight: Double,
    minZoom: Double,
    maxZoom: Double,
    insetTop: Double = 0.0,
    insetLeft: Double = 0.0,
    insetBottom: Double = 0.0,
    insetRight: Double = 0.0,
): RaftWebViewViewportRestorePlan? {
    if (!wanted.isValid) return null
    if (!currentZoom.isFinite() || currentZoom <= 0.0) return null
    if (!currentContentWidth.isFinite() || !currentContentHeight.isFinite()) return null
    if (!viewportWidth.isFinite() || viewportWidth <= 0.0 || !viewportHeight.isFinite() || viewportHeight <= 0.0) return null
    val lo = if (minZoom.isFinite() && minZoom > 0.0) minZoom else currentZoom
    val hi = if (maxZoom.isFinite() && maxZoom >= lo) maxZoom else maxOf(lo, wanted.zoomScale)
    val zoom = wanted.zoomScale.coerceIn(lo, hi)
    val factor = zoom / currentZoom
    val contentWidth = currentContentWidth * factor
    val contentHeight = currentContentHeight * factor
    val minX = 0.0 - insetLeft
    val minY = 0.0 - insetTop
    val maxX = maxOf(minX, contentWidth - viewportWidth + insetRight)
    val maxY = maxOf(minY, contentHeight - viewportHeight + insetBottom)
    val x = wanted.offsetX.coerceIn(minX, maxX)
    val y = wanted.offsetY.coerceIn(minY, maxY)
    val complete =
        abs(x - wanted.offsetX) <= RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON &&
            abs(y - wanted.offsetY) <= RAFT_WEBVIEW_VIEWPORT_OFFSET_EPSILON
    return RaftWebViewViewportRestorePlan(zoomScale = zoom, offsetX = x, offsetY = y, complete = complete)
}

/**
 * Whether the restored page is the document the sample was taken on: same scheme, host, port and
 * path (the query may lose one-time values, [raftWebViewRendererGoneRestoreUrl]; the fragment is
 * the page's own state).
 */
internal fun raftWebViewViewportRestoreSameDocument(expectedUrl: String, actualUrl: String): Boolean {
    fun key(url: String): String? {
        val trimmed = url.trim().substringBefore('#').substringBefore('?')
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = trimmed.substringAfter("://")
        val authority = rest.substringBefore('/').lowercase()
        if (authority.isEmpty()) return null
        val path = rest.substringAfter('/', "").trimEnd('/')
        return "$scheme://$authority/$path"
    }
    val expected = key(expectedUrl) ?: return false
    return expected == key(actualUrl)
}

/**
 * Stops a reclaim loop: when the page is reclaimed again within [windowMs] of a restore having
 * been applied, that counts as consecutive; after [maxConsecutive] such restores the page reloads
 * plainly (at its start) once, and the count starts over. The zoom itself is never limited.
 */
internal class RaftWebViewViewportRestoreGuard(
    private val maxConsecutive: Int = 2,
    private val windowMs: Long = 60_000L,
) {
    private var lastAppliedAtMs: Long? = null
    private var consecutive = 0

    /** A process termination at [nowMs]: whether its page may come back at its viewport. */
    fun onProcessGone(nowMs: Long): Boolean {
        val applied = lastAppliedAtMs
        lastAppliedAtMs = null
        if (applied == null || nowMs - applied > windowMs || nowMs < applied) {
            consecutive = 0
            return true
        }
        consecutive += 1
        if (consecutive >= maxConsecutive) {
            consecutive = 0
            return false
        }
        return true
    }

    /** A restore was applied at [nowMs]. */
    fun onRestoreApplied(nowMs: Long) {
        lastAppliedAtMs = nowMs
    }
}

/** Live in-app WKWebViews / WebViews at a moment, for the process-gone log line. */
internal data class RaftWebViewLiveCensus(
    val shown: Int,
    val keptAlive: Int,
    val spare: Int,
) {
    val total: Int get() = shown + keptAlive + spare

    fun logFields(): String = "liveWebViews=$total shown=$shown kept=$keptAlive spare=$spare"
}

private fun Double.forViewportLog(): String {
    if (!isFinite()) return "nan"
    val hundredths = kotlin.math.round(this * 100.0).toLong()
    val whole = hundredths / 100
    val frac = abs(hundredths % 100)
    return if (frac == 0L) {
        whole.toString()
    } else {
        val sign = if (hundredths < 0 && whole == 0L) "-" else ""
        "$sign$whole.${frac.toString().padStart(2, '0').trimEnd('0')}"
    }
}
