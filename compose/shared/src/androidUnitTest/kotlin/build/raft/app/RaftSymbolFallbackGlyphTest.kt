package build.raft.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.core.content.res.ResourcesCompat
import build.raft.app.compat.ui.KuiklyFont
import build.raft.app.compat.ui.raftTypefaceWithSymbolFallback
import build.raft.app.shared.R
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.text.font.FontFamily as ComposeFontFamily

/**
 * #proj-mobile:#628 (artin, HUAWEI): Archer's "↻" (U+21BB) drew as a box with "?", Space
 * Grotesk's own .notdef: the brand face has no ↻ and no system font on that phone had one either.
 * The brand faces now carry the bundled symbol face (res/font/raft_symbols_fallback.ttf) as a
 * custom fallback ahead of the system fonts.
 *
 * Each check draws one character with the real Android text stack (Minikin, native graphics) and
 * compares pixels:
 * - against U+0378 (unassigned, in no font): equal pixels would mean the .notdef box;
 * - against the symbol face alone: equal pixels prove the glyph comes from the bundled face, so it
 *   no longer depends on what the phone's system fonts cover;
 * - against plain Space Grotesk for glyphs it has: the brand face still draws them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class RaftSymbolFallbackGlyphTest {
    private val context = RuntimeEnvironment.getApplication()

    /**
     * The symbol face alone at [weight]: a bold brand face asks Minikin for weight 700, which it
     * fakes on the 400 symbol face (synthetic bold), so the reference asks for the same weight.
     */
    private fun symbolsOnly(weight: Int = 400): Typeface =
        Typeface.CustomFallbackBuilder(
            FontFamily.Builder(Font.Builder(context.resources, R.font.raft_symbols_fallback).build()).build(),
        ).setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT)).build()

    private fun weightOf(resId: Int): Int = Font.Builder(context.resources, resId).build().style.weight

    @Test
    fun glyphsMissingFromSpaceGroteskDrawFromTheBundledSymbolFace() {
        listOf(R.font.space_grotesk_regular, R.font.space_grotesk_bold, R.font.space_mono_regular).forEach { resId ->
            val typeface = assertNotNull(raftTypefaceWithSymbolFallback(context, resId))
            val tofu = draw(typeface, NotDef)
            val reference = symbolsOnly(weightOf(resId))
            MissingFromBrand.forEach { symbol ->
                val drawn = draw(typeface, symbol)
                assertFalse(drawn.contentEquals(tofu), "$symbol (res $resId) drew the .notdef box")
                assertTrue(drawn.contentEquals(draw(reference, symbol)), "$symbol (res $resId) is not the bundled symbol glyph")
            }
        }
    }

    @Test
    fun spaceGroteskKeepsTheGlyphsItHas() {
        val typeface = assertNotNull(raftTypefaceWithSymbolFallback(context, R.font.space_grotesk_regular))
        val plain = assertNotNull(ResourcesCompat.getFont(context, R.font.space_grotesk_regular))
        listOf("→", "≥", "∑", "a", "R", "7").forEach { brand ->
            assertTrue(draw(typeface, brand).contentEquals(draw(plain, brand)), "$brand no longer drawn by Space Grotesk")
        }
    }

    @Test
    fun emojiAndCjkSymbolsStillComeFromTheSystemFonts() {
        // Left out of the symbol face on purpose: the system emoji / CJK font draws them, as before.
        val typeface = assertNotNull(raftTypefaceWithSymbolFallback(context, R.font.space_grotesk_regular))
        val plain = assertNotNull(ResourcesCompat.getFont(context, R.font.space_grotesk_regular))
        val tofu = draw(typeface, NotDef)
        listOf("★", "○", "①", "✅", "☀").forEach { symbol ->
            val drawn = draw(typeface, symbol)
            assertFalse(drawn.contentEquals(tofu), "$symbol drew the .notdef box")
            assertTrue(drawn.contentEquals(draw(plain, symbol)), "$symbol no longer comes from the system font")
        }
    }

    @Test
    fun composeResolvesTheRaftFacesWithTheSymbolFallback() {
        // The path message bodies, markdown, previews and the composer take: KuiklyFont through
        // Compose's font resolver (RaftNativeSelectableText hands the same Typeface to its TextView).
        val resolver = createFontFamilyResolver(context)
        listOf(
            KuiklyFont("SpaceGrotesk-Regular", FontWeight.Normal) to FontWeight.Normal,
            KuiklyFont("SpaceGrotesk-SemiBold", FontWeight.SemiBold) to FontWeight.SemiBold,
            KuiklyFont("SpaceMono-Regular", FontWeight.Normal) to FontWeight.Normal,
        ).forEach { (font, weight) ->
            val typeface = resolver.resolve(ComposeFontFamily(font), weight).value as Typeface
            val tofu = draw(typeface, NotDef)
            val reference = symbolsOnly(weight.weight)
            MissingFromBrand.forEach { symbol ->
                val drawn = draw(typeface, symbol)
                assertFalse(drawn.contentEquals(tofu), "$symbol via $font drew the .notdef box")
                assertTrue(drawn.contentEquals(draw(reference, symbol)), "$symbol via $font is not the bundled symbol glyph")
            }
        }
    }

    private fun draw(typeface: Typeface, text: String): IntArray {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText(text, SIZE / 4f, SIZE * 0.7f, Paint().apply {
                this.typeface = typeface
                textSize = SIZE / 2f
                color = Color.BLACK
                isAntiAlias = true
            })
        }
        return IntArray(SIZE * SIZE).also { bitmap.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE) }
    }

    private companion object {
        const val SIZE = 96
        const val NotDef = "͸"

        /** Space Grotesk / Space Mono have none of these (the report's ↻ and the brief's list). */
        val MissingFromBrand = listOf("↻", "⇄", "✓", "⌘", "⟳", "⇧", "⌥", "∯", "⊕", "⏎", "␣")
    }
}
