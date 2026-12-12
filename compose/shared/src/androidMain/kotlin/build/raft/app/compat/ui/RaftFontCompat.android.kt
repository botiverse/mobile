package build.raft.app.compat.ui

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.res.ResourcesCompat
import build.raft.app.shared.R

actual fun KuiklyFont(name: String, weight: FontWeight, style: FontStyle): Font =
    RaftBundledFont(raftFontResourceId(raftFontResourceName(name)), weight, style)

// Static R.font references, not reflection on R.font fields: R8 inlines and strips the R class
// fields and resource shrinking drops fonts that no code references, so a getField lookup
// silently fell back to Regular for every weight in minified release builds.
private fun raftFontResourceId(resourceName: String): Int =
    when (resourceName) {
        "space_grotesk_light" -> R.font.space_grotesk_light
        "space_grotesk_regular" -> R.font.space_grotesk_regular
        "space_grotesk_medium" -> R.font.space_grotesk_medium
        "space_grotesk_semibold" -> R.font.space_grotesk_semibold
        "space_grotesk_bold" -> R.font.space_grotesk_bold
        "space_mono_regular" -> R.font.space_mono_regular
        "space_mono_bold" -> R.font.space_mono_bold
        else -> R.font.space_grotesk_regular
    }

/**
 * A bundled brand face (res/font [resId]) whose Typeface falls back, glyph by glyph, to the
 * bundled symbol face ([R.font.raft_symbols_fallback]) and then to the system fonts.
 *
 * Why (#proj-mobile:#628, artin on HUAWEI): Space Grotesk has no U+21BB "↻" (nor ⇄ ✓ ⌘ ...). A
 * plain `Font(resId)` Typeface already falls back to the system fonts, but on that phone no system
 * font covers ↻ (on stock Android only NotoSansSymbols-Regular-Subsetted.ttf does), so Minikin
 * drew Space Grotesk's own .notdef, a box with "?". The symbol face is a custom fallback, which
 * Minikin uses before the system fonts for the code points it has; the brand face still wins for
 * every glyph it really has. The symbol face leaves out emoji and GB 2312 symbols (○ ★ ① ...), so
 * those still come from the system emoji / CJK fonts as before (scripts/generate_symbol_fallback_font.py).
 *
 * API < 29 (no `Typeface.CustomFallbackBuilder`; the app's minSdk is 29, the library's 21) and a
 * failed build keep the old resource Typeface.
 */
internal class RaftBundledFont(
    val resId: Int,
    override val weight: FontWeight,
    override val style: FontStyle,
) : AndroidFont(FontLoadingStrategy.Blocking, RaftBundledFontLoader, FontVariation.Settings()) {
    override fun equals(other: Any?): Boolean =
        other is RaftBundledFont && other.resId == resId && other.weight == weight && other.style == style

    override fun hashCode(): Int = (resId * 31 + weight.hashCode()) * 31 + style.hashCode()

    override fun toString(): String = "RaftBundledFont(resId=$resId, weight=$weight, style=$style)"
}

private object RaftBundledFontLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface? =
        raftTypefaceWithSymbolFallback(context, (font as RaftBundledFont).resId)

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
}

/** The brand face [resId] with the symbol fallback and then the system fallback behind it. */
internal fun raftTypefaceWithSymbolFallback(context: Context, resId: Int): Typeface? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { RaftSymbolFallbackApi29.typeface(context.resources, resId) }.getOrNull()
            ?: ResourcesCompat.getFont(context, resId)
    } else {
        ResourcesCompat.getFont(context, resId)
    }

@RequiresApi(Build.VERSION_CODES.Q)
private object RaftSymbolFallbackApi29 {
    @Volatile
    private var symbols: android.graphics.fonts.FontFamily? = null

    private fun symbolFamily(resources: Resources): android.graphics.fonts.FontFamily =
        symbols ?: android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(resources, R.font.raft_symbols_fallback).build(),
        ).build().also { symbols = it }

    fun typeface(resources: Resources, resId: Int): Typeface {
        val brand = android.graphics.fonts.Font.Builder(resources, resId).build()
        return Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(brand).build())
            .addCustomFallback(symbolFamily(resources))
            // The face's own weight and slant, like the platform's Typeface for a font resource.
            .setStyle(brand.style)
            .build()
    }
}
