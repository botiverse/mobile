package build.raft.webcontainer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json

private const val OPAQUE_WHITE_ARGB: Int = 0xFFFFFFFF.toInt()
private const val ALPHA_OPAQUE_MASK: Int = 0xFF000000.toInt()

/** How [WebContainerView] chooses backdrop colors for its native safe-area gutters. */
enum class WebContainerSafeAreaColorMode {
    /**
     * Automatically samples opaque edge colors from the loaded web document (`elementFromPoint`
     * full-width ancestors at top/bottom, `<main>` / `#root`, `body`, `html`, and `<meta
     * name="theme-color">` fallback for top), falling back to [WebContainerSafeAreaPolicy.fallbackBackdropArgb]
     * / [WebContainerConfig.backgroundArgb] before first paint or when the page paints no opaque
     * background.
     */
    AutoFromPage,

    /** Always paints safe-area gutters with the configured fallback/background color. */
    Fixed,
}

/**
 * Opaque ARGB (`0xFF_RRGGBB`) edge colors automatically sampled from the active top-level web
 * document, or `null` when the page has not painted an opaque background for that edge.
 */
@Immutable
data class WebPageSafeAreaColors(
    val topArgb: Int? = null,
    val bottomArgb: Int? = null,
) {
    val isSpecified: Boolean
        get() = topArgb != null || bottomArgb != null

    /** Effective top backdrop ARGB (`topArgb` -> `bottomArgb` -> opaque [fallbackArgb]). */
    fun resolveTopArgb(fallbackArgb: Int): Int =
        topArgb ?: bottomArgb ?: normalizeFallbackArgb(fallbackArgb)

    /** Effective bottom/horizontal backdrop ARGB (`bottomArgb` -> `topArgb` -> opaque [fallbackArgb]). */
    fun resolveBottomArgb(fallbackArgb: Int): Int =
        bottomArgb ?: topArgb ?: normalizeFallbackArgb(fallbackArgb)

    companion object {
        val Unspecified = WebPageSafeAreaColors()
    }
}

/**
 * Declarative safe-area containment policy owned by [WebContainerView].
 *
 * Reserving safe-area gutters at the container layer guarantees web surfaces never bleed behind
 * status bars, display cutouts, home indicators, navigation bars, or software keyboards — even
 * when third-party pages, arbitrary HTML attachments, or first-party SPAs during scroll/keyboard
 * transitions do not obey `env(safe-area-inset-*)`.
 */
@Immutable
data class WebContainerSafeAreaPolicy(
    /** Reserve the top window safe area (status bar / top cutout) above the WebView. */
    val applyTop: Boolean = false,
    /** Reserve the bottom window safe area (navigation bar / home indicator) below the WebView. */
    val applyBottom: Boolean = false,
    /** Reserve physical left/right display cutout / side navigation safe area around the WebView. */
    val applyHorizontal: Boolean = false,
    /**
     * Expand the bottom gutter to clear the software keyboard (`imeBottomDp`) when larger than the
     * bottom system bar. Ignored on Android when Chromium handles IME natively
     * (`NativeImeHostNavBar` / `NativeImeAndBottomSystemBars`).
     */
    val applyIme: Boolean = false,
    /**
     * Extra non-safe-area bottom clearance (in dp) reserved below the WebView inside the same
     * backdrop container (for example a floating bottom tab dock).
     */
    val extraBottomDp: Float = 0f,
    /** How gutter backdrop colors are resolved (auto-sampled from the loaded page by default). */
    val colorMode: WebContainerSafeAreaColorMode = WebContainerSafeAreaColorMode.AutoFromPage,
    /**
     * Explicit fallback ARGB (`0xFF_RRGGBB`) for safe-area gutters before first paint or when a
     * page has no opaque background. `0` falls back to [WebContainerConfig.backgroundArgb], then
     * opaque white (`0xFFFFFFFF`).
     */
    val fallbackBackdropArgb: Int = 0,
) {
    val hasAnyEdge: Boolean
        get() = applyTop || applyBottom || applyHorizontal || applyIme || extraBottomDp > 0f

    val wantsAutoPageColors: Boolean
        get() = hasAnyEdge && colorMode == WebContainerSafeAreaColorMode.AutoFromPage

    companion object {
        /** No container-managed safe-area gutters (e.g. floating mini-window or embedded card). */
        val None = WebContainerSafeAreaPolicy()

        /** Full-screen web surface with no native top bar (e.g. Onboarding / Server Setup). */
        val FullScreen =
            WebContainerSafeAreaPolicy(
                applyTop = true,
                applyBottom = true,
                applyHorizontal = true,
                applyIme = true,
            )

        /**
         * Web surface rendered below a native top header bar (Settings web pages, Release Notes,
         * In-App Browser, HTML attachment preview): the native header clears top, while the
         * container protects bottom + horizontal cutouts + IME.
         */
        val BelowNativeTopBar =
            WebContainerSafeAreaPolicy(
                applyTop = false,
                applyBottom = true,
                applyHorizontal = true,
                applyIme = true,
            )
    }
}

/**
 * Snapshot of physical host window safe-area + IME insets in dp for [WebContainerView].
 *
 * Host apps with custom authoritative inset bridges (such as Raft's per-window insets & smooth
 * keyboard tracker) provide this via [LocalWebContainerHostInsets]. Standalone callers with no
 * provider automatically fall back to Compose `WindowInsets`.
 */
@Immutable
data class WebContainerHostWindowInsets(
    val topDp: Float = 0f,
    val bottomDp: Float = 0f,
    val leftDp: Float = 0f,
    val rightDp: Float = 0f,
    val imeBottomDp: Float = 0f,
) {
    companion object {
        val Zero = WebContainerHostWindowInsets()
    }
}

/** Optional authoritative host window insets for [WebContainerView]. */
val LocalWebContainerHostInsets = compositionLocalOf<WebContainerHostWindowInsets?> { null }

/** Resolved physical safe-area gutter dimensions (in dp) rendered around the native WebView. */
@Immutable
data class WebContainerResolvedSafeArea(
    val topDp: Float = 0f,
    val bottomDp: Float = 0f,
    val leftDp: Float = 0f,
    val rightDp: Float = 0f,
) {
    val isZero: Boolean
        get() = topDp <= 0f && bottomDp <= 0f && leftDp <= 0f && rightDp <= 0f

    companion object {
        val Zero = WebContainerResolvedSafeArea()
    }
}

/**
 * Pure inset resolver combining [policy], [hostInsets], and Android Chromium's [androidInsetMode].
 *
 * On Android (`platformAppliesNativeAndroidInsets = true`):
 * - [WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars] (M144+): Chromium natively handles
 *   both `ime()` and bottom `systemBars()`, so only [WebContainerSafeAreaPolicy.extraBottomDp]
 *   remains at the bottom while top & horizontal protection still honor [policy].
 * - [WebContainerAndroidInsetMode.NativeImeHostNavBar] (M139-M143): Chromium natively handles
 *   `ime()`, while the host reserves static bottom system bar + extra bottom clearance.
 * - [WebContainerAndroidInsetMode.HostHandled] (< M139 or explicit host ownership): the host
 *   reserves `maxOf(bottomSafeArea + extraBottom, imeBottom)`.
 *
 * On iOS / Desktop (`platformAppliesNativeAndroidInsets = false`):
 * - Shrinking `WKWebView`'s frame inside the safe area / above the keyboard automatically zeroes
 *   UIKit's `WKWebView.safeAreaInsets` and keyboard overlap on the reserved edges (zero double
 *   padding), so every requested edge in [policy] is applied deterministically.
 */
fun resolveWebContainerSafeAreaPadding(
    policy: WebContainerSafeAreaPolicy,
    hostInsets: WebContainerHostWindowInsets,
    androidInsetMode: WebContainerAndroidInsetMode = WebContainerAndroidInsetMode.HostHandled,
    platformAppliesNativeAndroidInsets: Boolean = false,
): WebContainerResolvedSafeArea {
    if (!policy.hasAnyEdge) return WebContainerResolvedSafeArea.Zero
    val topDp = if (policy.applyTop) hostInsets.topDp.finiteNonNegative() else 0f
    val leftDp = if (policy.applyHorizontal) hostInsets.leftDp.finiteNonNegative() else 0f
    val rightDp = if (policy.applyHorizontal) hostInsets.rightDp.finiteNonNegative() else 0f
    val extraBottom = policy.extraBottomDp.finiteNonNegative()
    val systemBottom = if (policy.applyBottom) hostInsets.bottomDp.finiteNonNegative() else 0f
    val imeBottom = if (policy.applyIme) hostInsets.imeBottomDp.finiteNonNegative() else 0f
    val bottomDp =
        if (platformAppliesNativeAndroidInsets) {
            when (androidInsetMode) {
                WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars -> extraBottom
                WebContainerAndroidInsetMode.NativeImeHostNavBar -> systemBottom + extraBottom
                WebContainerAndroidInsetMode.HostHandled -> maxOf(systemBottom + extraBottom, imeBottom)
            }
        } else {
            maxOf(systemBottom + extraBottom, imeBottom)
        }
    return WebContainerResolvedSafeArea(
        topDp = topDp,
        bottomDp = bottomDp,
        leftDp = leftDp,
        rightDp = rightDp,
    )
}

/**
 * Resolves the effective opaque ARGB `(topArgb, bottomArgb)` gutter backdrop colors from [policy],
 * [sampled] page colors, and [configBackgroundArgb].
 */
fun resolveWebContainerSafeAreaColors(
    policy: WebContainerSafeAreaPolicy,
    sampled: WebPageSafeAreaColors,
    configBackgroundArgb: Int,
): Pair<Int, Int> {
    val fallback =
        when {
            policy.fallbackBackdropArgb != 0 -> normalizeFallbackArgb(policy.fallbackBackdropArgb)
            configBackgroundArgb != 0 -> normalizeFallbackArgb(configBackgroundArgb)
            else -> OPAQUE_WHITE_ARGB
        }
    if (policy.colorMode == WebContainerSafeAreaColorMode.Fixed) {
        return fallback to fallback
    }
    return sampled.resolveTopArgb(fallback) to sampled.resolveBottomArgb(fallback)
}

/**
 * WCAG relative luminance check for choosing dark vs. light system status-bar icons over [argb].
 */
fun isWebContainerColorLight(argb: Int): Boolean {
    val r = ((argb ushr 16) and 0xFF) / 255.0
    val g = ((argb ushr 8) and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
    return luminance >= 0.5
}

/**
 * Read-only, zero-DOM-mutation, zero-global-pollution JavaScript probe executed by the native host
 * via `evaluateJavaScript` (isolated `WKContentWorld.defaultClientWorld` on iOS) to sample the
 * rendered opaque top and bottom edge colors of the active top-level document.
 *
 * Uses an off-DOM 1x1 `<canvas>` (never appended to the DOM) so modern CSS color spaces such as
 * `oklch(...)` and `color(display-p3 ...)` as well as translucent headers/overlays composite
 * accurately into sRGB `rgb(r,g,b)` without any `window.*` bridge exposure.
 *
 * Returns `"<topCss>|<bottomCss>"` (either side may be empty when unpainted/transparent).
 */
const val WebContainerSafeAreaColorProbeScript: String =
    "(function(){try{" +
        "var d=document,w=window;" +
        "var vw=w.innerWidth||(d.documentElement&&d.documentElement.clientWidth)||0;" +
        "var vh=w.innerHeight||(d.documentElement&&d.documentElement.clientHeight)||0;" +
        "var fp=!!d.getElementById('__raft_wc_fp');" +
        "var cv=null;" +
        "var getCv=function(){if(cv!==null)return cv;try{var c=d.createElement('canvas');c.width=1;c.height=1;cv=c.getContext('2d');}catch(_){cv=false;}return cv;};" +
        "var bgOf=function(el){if(!el||el.nodeType!==1)return '';var c=w.getComputedStyle(el).backgroundColor||'';if(!c||c==='transparent'||c==='none')return '';return c;};" +
        "var norm=function(c){if(!c)return '';var ctx=getCv();if(!ctx)return c;try{ctx.clearRect(0,0,1,1);ctx.fillStyle='rgba(0,0,0,0)';ctx.fillStyle=c;ctx.fillRect(0,0,1,1);var p=ctx.getImageData(0,0,1,1).data;return p[3]>=242?'rgb('+p[0]+','+p[1]+','+p[2]+')':'';}catch(_){return c;}};" +
        "var composite=function(colors){" +
        "var ctx=getCv();" +
        "if(!ctx){for(var i=colors.length-1;i>=0;i--){if(colors[i])return colors[i];}return '';}" +
        "try{ctx.clearRect(0,0,1,1);for(var i=0;i<colors.length;i++){var c=colors[i];if(!c)continue;ctx.fillStyle='rgba(0,0,0,0)';ctx.fillStyle=c;ctx.fillRect(0,0,1,1);}" +
        "var p=ctx.getImageData(0,0,1,1).data;return p[3]>=242?'rgb('+p[0]+','+p[1]+','+p[2]+')':'';}catch(_){" +
        "for(var j=colors.length-1;j>=0;j--){if(colors[j])return colors[j];}return '';}};" +
        "var baseStack=function(){var s=[];if(!fp){var h=bgOf(d.documentElement);if(h)s.push(h);var b=bgOf(d.body);if(b)s.push(b);}" +
        "var m=d.querySelector('main')||(d.getElementById('root')&&d.getElementById('root').firstElementChild);" +
        "if(m&&m.getBoundingClientRect){var r=m.getBoundingClientRect();if(r.width>=vw*0.85&&r.height>=vh*0.5){var mc=bgOf(m);if(mc)s.push(mc);}}" +
        "return s;};" +
        "var sampleEdge=function(y){" +
        "if(!vw||!vh||!d.elementFromPoint)return '';" +
        "var xs=[Math.max(0,Math.min(vw-1,Math.round(vw*0.5))),Math.max(0,Math.min(vw-1,Math.round(vw*0.15)))];" +
        "for(var k=0;k<xs.length;k++){" +
        "var el=d.elementFromPoint(xs[k],y);var chain=[];" +
        "while(el&&el!==d.documentElement&&el!==d.body){" +
        "var r=el.getBoundingClientRect?el.getBoundingClientRect():null;" +
        "if(r&&r.width>=vw*0.85){var c=bgOf(el);if(c)chain.push(c);}" +
        "el=el.parentElement;}" +
        "var stack=[];if(!fp){var h=bgOf(d.documentElement);if(h)stack.push(h);var b=bgOf(d.body);if(b)stack.push(b);}" +
        "for(var i=chain.length-1;i>=0;i--)stack.push(chain[i]);" +
        "var res=composite(stack);if(res)return res;}" +
        "return '';};" +
        "var metaColor=function(){" +
        "var metas=d.querySelectorAll('meta[name=\"theme-color\" i]');" +
        "for(var i=0;i<metas.length;i++){" +
        "var media=metas[i].getAttribute('media');" +
        "if(media&&w.matchMedia&&!w.matchMedia(media).matches)continue;" +
        "var v=(metas[i].getAttribute('content')||'').trim();" +
        "if(v){var n=norm(v);if(n)return n;}}" +
        "return '';};" +
        "var fb=composite(baseStack());" +
        "var topY=Math.max(0,Math.min(vh-1,1));" +
        "var botY=Math.max(0,Math.min(vh-1,vh-2));" +
        "var top=sampleEdge(topY)||fb||metaColor();" +
        "var bot=sampleEdge(botY)||fb;" +
        "return String(top||'').replace(/\\|/g,'')+'|'+String(bot||'').replace(/\\|/g,'');" +
        "}catch(_){return '';}})();"

/**
 * Decodes the result string returned by [WebContainerSafeAreaColorProbeScript] across both Android
 * (`WebView.evaluateJavascript` JSON-quoted string) and iOS (`WKWebView.evaluateJavaScript` raw
 * `String`).
 */
fun decodeWebContainerSafeAreaColorProbe(raw: String?): WebPageSafeAreaColors {
    val unwrapped = unwrapEvaluatedJsString(raw) ?: return WebPageSafeAreaColors.Unspecified
    val sep = unwrapped.indexOf('|')
    if (sep < 0) return WebPageSafeAreaColors.Unspecified
    val topRaw = unwrapped.substring(0, sep).trim()
    val bottomRaw = unwrapped.substring(sep + 1).trim()
    return WebPageSafeAreaColors(
        topArgb = parseWebContainerCssColorToOpaqueArgb(topRaw),
        bottomArgb = parseWebContainerCssColorToOpaqueArgb(bottomRaw),
    )
}

/**
 * Parses a CSS color literal (`rgb(...)`, `rgba(...)`, `#rgb`, `#rgba`, `#rrggbb`, `#rrggbbaa`,
 * `hsl(...)`, `hsla(...)`, `white`, `black`) into an opaque ARGB int (`0xFF_RRGGBB`), returning
 * `null` for transparent, semi-transparent (`alpha < minAlpha`), or invalid inputs.
 */
fun parseWebContainerCssColorToOpaqueArgb(
    raw: String?,
    minAlpha: Float = 0.95f,
): Int? {
    val s = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (s == "transparent" || s == "none" || s == "inherit" || s == "initial" || s == "unset") return null
    if (s == "white") return OPAQUE_WHITE_ARGB
    if (s == "black") return ALPHA_OPAQUE_MASK
    if (s.startsWith("#")) return parseHexColorToOpaqueArgb(s.substring(1), minAlpha)
    if (s.startsWith("rgb(") || s.startsWith("rgba(")) return parseRgbFunctionToOpaqueArgb(s, minAlpha)
    if (s.startsWith("hsl(") || s.startsWith("hsla(")) return parseHslFunctionToOpaqueArgb(s, minAlpha)
    return null
}

private fun unwrapEvaluatedJsString(raw: String?): String? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
    if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
        return runCatching { Json.decodeFromString<String>(trimmed) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
    return trimmed
}

private fun parseHexColorToOpaqueArgb(hex: String, minAlpha: Float): Int? {
    if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
    return when (hex.length) {
        3 -> {
            val r = hex[0].digitToInt(16) * 17
            val g = hex[1].digitToInt(16) * 17
            val b = hex[2].digitToInt(16) * 17
            packOpaqueArgb(r, g, b)
        }
        4 -> {
            val r = hex[0].digitToInt(16) * 17
            val g = hex[1].digitToInt(16) * 17
            val b = hex[2].digitToInt(16) * 17
            val a = (hex[3].digitToInt(16) * 17) / 255f
            if (a < minAlpha) null else packOpaqueArgb(r, g, b)
        }
        6 -> {
            val rgb = hex.toIntOrNull(16) ?: return null
            ALPHA_OPAQUE_MASK or (rgb and 0x00FFFFFF)
        }
        8 -> {
            val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
            val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
            val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
            val a = (hex.substring(6, 8).toIntOrNull(16) ?: return null) / 255f
            if (a < minAlpha) null else packOpaqueArgb(r, g, b)
        }
        else -> null
    }
}

private fun parseRgbFunctionToOpaqueArgb(css: String, minAlpha: Float): Int? {
    if (!css.endsWith(")")) return null
    val openIdx = css.indexOf('(')
    if (openIdx < 0) return null
    val body = css.substring(openIdx + 1, css.length - 1).trim()
    val (channelTokens, alphaToken) = splitCssColorChannelsAndAlpha(body) ?: return null
    if (channelTokens.size != 3) return null
    val r = parseRgbChannel(channelTokens[0]) ?: return null
    val g = parseRgbChannel(channelTokens[1]) ?: return null
    val b = parseRgbChannel(channelTokens[2]) ?: return null
    val alpha = if (alphaToken != null) parseAlphaChannel(alphaToken) ?: return null else 1f
    if (alpha < minAlpha) return null
    return packOpaqueArgb(r, g, b)
}

private fun parseHslFunctionToOpaqueArgb(css: String, minAlpha: Float): Int? {
    if (!css.endsWith(")")) return null
    val openIdx = css.indexOf('(')
    if (openIdx < 0) return null
    val body = css.substring(openIdx + 1, css.length - 1).trim()
    val (channelTokens, alphaToken) = splitCssColorChannelsAndAlpha(body) ?: return null
    if (channelTokens.size != 3) return null
    val hueDeg = parseHueDegrees(channelTokens[0]) ?: return null
    val sat = parsePercent01(channelTokens[1]) ?: return null
    val light = parsePercent01(channelTokens[2]) ?: return null
    val alpha = if (alphaToken != null) parseAlphaChannel(alphaToken) ?: return null else 1f
    if (alpha < minAlpha) return null
    val c = (1f - abs(2f * light - 1f)) * sat
    val hPrime = (((hueDeg % 360f) + 360f) % 360f) / 60f
    val x = c * (1f - abs((hPrime % 2f) - 1f))
    val (r1, g1, b1) =
        when {
            hPrime < 1f -> Triple(c, x, 0f)
            hPrime < 2f -> Triple(x, c, 0f)
            hPrime < 3f -> Triple(0f, c, x)
            hPrime < 4f -> Triple(0f, x, c)
            hPrime < 5f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
    val m = light - c / 2f
    val r = ((r1 + m).coerceIn(0f, 1f) * 255f).roundToInt()
    val g = ((g1 + m).coerceIn(0f, 1f) * 255f).roundToInt()
    val b = ((b1 + m).coerceIn(0f, 1f) * 255f).roundToInt()
    return packOpaqueArgb(r, g, b)
}

private fun splitCssColorChannelsAndAlpha(body: String): Pair<List<String>, String?>? {
    if (body.isEmpty()) return null
    return if (body.contains(',')) {
        if (body.contains('/')) return null
        val parts = body.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        when (parts.size) {
            3 -> parts to null
            4 -> parts.subList(0, 3) to parts[3]
            else -> null
        }
    } else {
        val slashParts = body.split('/')
        if (slashParts.size > 2) return null
        val channels = slashParts[0].trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val alpha = slashParts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        if (slashParts.size == 2 && alpha == null) return null
        channels to alpha
    }
}

private fun parseRgbChannel(token: String): Int? =
    if (token.endsWith("%")) {
        val pct = token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        (pct.coerceIn(0f, 100f) * 2.55f).roundToInt().coerceIn(0, 255)
    } else {
        val value = token.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        value.roundToInt().coerceIn(0, 255)
    }

private fun parseAlphaChannel(token: String): Float? =
    if (token.endsWith("%")) {
        val pct = token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        (pct / 100f).coerceIn(0f, 1f)
    } else {
        val value = token.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        value.coerceIn(0f, 1f)
    }

private fun parseHueDegrees(token: String): Float? =
    when {
        token.endsWith("deg") -> token.dropLast(3).toFloatOrNull()?.takeIf { it.isFinite() }
        token.endsWith("turn") -> token.dropLast(4).toFloatOrNull()?.takeIf { it.isFinite() }?.let { it * 360f }
        token.endsWith("rad") -> token.dropLast(3).toFloatOrNull()?.takeIf { it.isFinite() }?.let { it * (180f / kotlin.math.PI.toFloat()) }
        token.endsWith("grad") -> token.dropLast(4).toFloatOrNull()?.takeIf { it.isFinite() }?.let { it * 0.9f }
        else -> token.toFloatOrNull()?.takeIf { it.isFinite() }
    }

private fun parsePercent01(token: String): Float? {
    if (!token.endsWith("%")) return null
    val pct = token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return (pct / 100f).coerceIn(0f, 1f)
}

private fun packOpaqueArgb(r: Int, g: Int, b: Int): Int =
    ALPHA_OPAQUE_MASK or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

private fun normalizeFallbackArgb(argb: Int): Int =
    if (argb == 0) OPAQUE_WHITE_ARGB else ALPHA_OPAQUE_MASK or (argb and 0x00FFFFFF)

private fun Float.finiteNonNegative(): Float =
    if (isFinite() && this > 0f) this else 0f

/**
 * Wraps a native WebView host composable with declarative safe-area gutters painted using the
 * auto-sampled (or fallback) top and bottom backdrop colors.
 *
 * Horizontal cutouts use Compose `windowInsetsPadding` backed by a single stable [WindowInsets]
 * identity so ancestor-consumed edges (e.g. a left navigation rail or split-pane inner seam) are
 * never padded twice and rotation never triggers detached-node `update()` crashes.
 */
@Composable
fun WebContainerSafeAreaFrame(
    policy: WebContainerSafeAreaPolicy,
    sampledColors: WebPageSafeAreaColors,
    configBackgroundArgb: Int,
    androidInsetMode: WebContainerAndroidInsetMode,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    if (!policy.hasAnyEdge) {
        content(modifier)
        return
    }
    val hostInsets = LocalWebContainerHostInsets.current ?: rememberFallbackWebContainerHostInsets(policy)
    val resolved =
        resolveWebContainerSafeAreaPadding(
            policy = policy,
            hostInsets = hostInsets,
            androidInsetMode = androidInsetMode,
            platformAppliesNativeAndroidInsets = webContainerPlatformAppliesNativeAndroidInsets,
        )
    val (topArgb, bottomArgb) =
        resolveWebContainerSafeAreaColors(
            policy = policy,
            sampled = sampledColors,
            configBackgroundArgb = configBackgroundArgb,
        )
    val topColor = Color(topArgb)
    val bottomColor = Color(bottomArgb)
    val stableHorizontalInsets =
        rememberStableWebContainerWindowInsets(
            WindowInsets(
                left = resolved.leftDp.dp,
                right = resolved.rightDp.dp,
            ),
        )
    Column(modifier = modifier.background(bottomColor)) {
        if (resolved.topDp > 0f) {
            Spacer(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(resolved.topDp.dp)
                        .background(topColor),
            )
        }
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(bottomColor)
                    .then(
                        if (policy.applyHorizontal) {
                            Modifier.windowInsetsPadding(stableHorizontalInsets)
                        } else {
                            Modifier
                        },
                    ),
        ) {
            content(Modifier.fillMaxSize())
        }
        if (resolved.bottomDp > 0f) {
            Spacer(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(resolved.bottomDp.dp)
                        .background(bottomColor),
            )
        }
    }
}

@Composable
private fun rememberFallbackWebContainerHostInsets(
    policy: WebContainerSafeAreaPolicy,
): WebContainerHostWindowInsets {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val topBars = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val bottomBars = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
    val ime = WindowInsets.ime
    val topDp = if (policy.applyTop) with(density) { topBars.getTop(density).toDp().value } else 0f
    val bottomDp = if (policy.applyBottom) with(density) { bottomBars.getBottom(density).toDp().value } else 0f
    val leftDp =
        if (policy.applyHorizontal) {
            with(density) { bottomBars.getLeft(density, layoutDirection).toDp().value }
        } else {
            0f
        }
    val rightDp =
        if (policy.applyHorizontal) {
            with(density) { bottomBars.getRight(density, layoutDirection).toDp().value }
        } else {
            0f
        }
    val imeBottomDp = if (policy.applyIme) with(density) { ime.getBottom(density).toDp().value } else 0f
    return WebContainerHostWindowInsets(
        topDp = topDp,
        bottomDp = bottomDp,
        leftDp = leftDp,
        rightDp = rightDp,
        imeBottomDp = imeBottomDp,
    )
}

/** Keeps one stable [WindowInsets] identity across rotations so Compose never re-runs `update()`. */
@Composable
private fun rememberStableWebContainerWindowInsets(insets: WindowInsets): WindowInsets {
    val stable = remember { StableWebContainerWindowInsets(insets) }
    stable.current = insets
    return stable
}

@Stable
private class StableWebContainerWindowInsets(initial: WindowInsets) : WindowInsets {
    var current: WindowInsets by mutableStateOf(initial)

    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int =
        current.getLeft(density, layoutDirection)

    override fun getTop(density: Density): Int = current.getTop(density)

    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int =
        current.getRight(density, layoutDirection)

    override fun getBottom(density: Density): Int = current.getBottom(density)

    override fun toString(): String = "StableWebContainerWindowInsets($current)"
}

/**
 * Scroll nudge run in `WKContentWorld.defaultClientWorld` when an iOS keyboard shrinks a WebView
 * container via Compose `imeBottom` padding (`OnFocusBehavior.DoNothing`). WebKit's native focus
 * scroll executes before Compose shrinks the frame, so a focused input near the bottom can remain
 * clipped below the keyboard unless nudged into the shrunk viewport.
 */
const val WEB_CONTAINER_SCROLL_FOCUSED_INPUT_SCRIPT: String =
    "(function(){" +
        "var el=document.activeElement;" +
        "while(el&&el.shadowRoot&&el.shadowRoot.activeElement){el=el.shadowRoot.activeElement;}" +
        "if(!el||el===document.body||el===document.documentElement)return;" +
        "var tag=(el.tagName||'').toUpperCase();" +
        "var editable=tag==='INPUT'||tag==='TEXTAREA'||tag==='SELECT'||!!el.isContentEditable;" +
        "if(!editable)return;" +
        "var r=el.getBoundingClientRect();" +
        "if(r.width<=0&&r.height<=0)return;" +
        "var vh=window.innerHeight||(document.documentElement&&document.documentElement.clientHeight)||0;" +
        "if(vh<=0)return;" +
        "if(r.bottom>vh-12||r.top<12){" +
            "try{el.scrollIntoView({block:'center',inline:'nearest',behavior:'auto'});}" +
            "catch(_){try{el.scrollIntoView(false);}catch(__){}}" +
        "}" +
    "})();"

private const val IME_VIEWPORT_SHRINK_MIN_DELTA_PT: Double = 80.0
private const val IME_VIEWPORT_WIDTH_TOLERANCE_PT: Double = 2.0

/**
 * Tracks a WebView container's bounds in points to detect when an IME shrinks the viewport
 * vertically at the same width — handling both single-step and frame-by-frame animated keyboard
 * transitions without misfiring on initial layout, keyboard dismissal, or orientation changes.
 */
class WebContainerImeViewportScrollTracker {
    private var lastWidthPt: Double = 0.0
    private var lastHeightPt: Double = 0.0
    private var peakHeightPt: Double = 0.0

    fun onLayout(widthPt: Double, heightPt: Double): Boolean {
        if (!widthPt.isFinite() || !heightPt.isFinite() || widthPt <= 0.0 || heightPt <= 0.0) {
            return false
        }
        val firstLayout = lastWidthPt <= 0.0 || lastHeightPt <= 0.0
        val widthChanged = !firstLayout && abs(widthPt - lastWidthPt) > IME_VIEWPORT_WIDTH_TOLERANCE_PT
        if (firstLayout || widthChanged) {
            lastWidthPt = widthPt
            lastHeightPt = heightPt
            peakHeightPt = heightPt
            return false
        }
        val previousHeight = lastHeightPt
        lastWidthPt = widthPt
        lastHeightPt = heightPt
        if (heightPt >= peakHeightPt) {
            peakHeightPt = heightPt
            return false
        }
        return heightPt < previousHeight && (peakHeightPt - heightPt) >= IME_VIEWPORT_SHRINK_MIN_DELTA_PT
    }

    fun reset() {
        lastWidthPt = 0.0
        lastHeightPt = 0.0
        peakHeightPt = 0.0
    }
}
