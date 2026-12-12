package build.raft.app

import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.core.content.res.ResourcesCompat
import build.raft.app.shared.R
import build.raft.designsystem.theme.RaftFonts
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTypography
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#628 follow-up: a line holding a symbol from the bundled symbol face
 * (res/font/raft_symbols_fallback.ttf) is exactly as tall as a Latin-only line in the same style.
 *
 * The raft styles use [androidx.compose.ui.text.style.LineHeightStyle.Mode.Tight], so Android
 * still grows a line to the extent of any fallback font in it. The symbol face therefore carries
 * Space Grotesk's vertical metrics (scripts/generate_symbol_fallback_font.py); with the system
 * font that drew ⋯ before #6761, the "#q4-launch · Comments · ⋯" caption in the
 * artifact.viewer.page-bar golden was 2dp taller than its Latin neighbours.
 *
 * Lays the text out with the real Android text stack (Minikin, native graphics) and the app's own
 * font families (KuiklyFont -> brand face + symbol fallback), at the phone and wide scales.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RaftSymbolFallbackLineHeightTest {
    private val context = RuntimeEnvironment.getApplication()
    private val resolver = createFontFamilyResolver(context)
    private val fonts = RaftFonts(sans = raftMultiWeightFontFamily("sans"), mono = raftMultiWeightFontFamily("mono"))

    @Test @Config(sdk = [34])
    fun symbolLinesKeepTheLatinLineHeightOnAndroid14() = assertSymbolLinesKeepTheLatinLineHeight()

    @Test @Config(sdk = [35])
    fun symbolLinesKeepTheLatinLineHeightOnAndroid15() = assertSymbolLinesKeepTheLatinLineHeight()

    @Test @Config(sdk = [34])
    fun aSymbolInTheMiddleLineDoesNotShiftTheLinesBelow() {
        val body = RaftTypography.from(fonts).body
        val latin = layout("Latin line one\nLatin line two\nLatin line three", body)
        val symbols = layout("Latin line one\nretry ↻ done ✓ more ⋯\nLatin line three", body)
        assertEquals(3, symbols.lineCount)
        (0 until 3).forEach { line ->
            assertEquals(latin.getLineTop(line), symbols.getLineTop(line), "line $line top")
            assertEquals(latin.getLineBaseline(line), symbols.getLineBaseline(line), "line $line baseline")
        }
        assertEquals(latin.height, symbols.height, "paragraph height")
    }

    @Test @Config(sdk = [34])
    fun theCheckSeesTheSystemFallbackGrowTheLine() {
        // Guards the guard: the same caption with plain Space Grotesk (system fallback for ⋯, as
        // before #6761) is taller, so the equalities above would catch a symbol face with taller
        // metrics than the brand face.
        val plain = assertNotNull(ResourcesCompat.getFont(context, R.font.space_grotesk_medium))
        val caption = RaftTypography.from(fonts).caption
        val systemFallback = caption.copy(fontFamily = FontFamily(plain))
        val latin = layout(LatinMeta, systemFallback)
        val symbol = layout(SymbolMeta, systemFallback)
        assertTrue(symbol.height > latin.height, "system fallback ⋯: ${symbol.height} vs Latin ${latin.height}")
    }

    private fun assertSymbolLinesKeepTheLatinLineHeight() {
        val styles =
            listOf(RaftScale.Compact, RaftScale.Wide).flatMap { scale ->
                val type = RaftTypography.from(fonts, scale = scale)
                listOf(
                    "$scale body" to type.body,
                    "$scale callout" to type.callout,
                    "$scale footnote" to type.footnote,
                    "$scale caption" to type.caption,
                    "$scale cardTitle" to type.cardTitle,
                    "$scale monoCode" to type.monoCode,
                )
            }
        styles.forEach { (name, style) ->
            val latin = layout(LatinMeta, style)
            Symbols.forEach { symbol ->
                val text = "Comments $symbol done"
                val line = layout(text, style)
                assertEquals(1, line.lineCount, "$name: \"$text\" wrapped")
                assertEquals(latin.height, line.height, "$name: height of \"$text\"")
                assertEquals(latin.firstBaseline, line.firstBaseline, "$name: baseline of \"$text\"")
            }
            val meta = layout(SymbolMeta, style)
            assertEquals(latin.height, meta.height, "$name: height of \"$SymbolMeta\"")
            assertEquals(latin.firstBaseline, meta.firstBaseline, "$name: baseline of \"$SymbolMeta\"")
        }
    }

    private fun layout(text: String, style: TextStyle): Paragraph =
        Paragraph(
            text = text,
            style = style,
            width = 5000f,
            density = Density(DENSITY),
            fontFamilyResolver = resolver,
        )

    private companion object {
        const val DENSITY = 3f
        const val LatinMeta = "#q4-launch · Comments · x"
        const val SymbolMeta = "#q4-launch · Comments · ⋯"

        /** Not in Space Grotesk / Space Mono: drawn by the bundled symbol face. */
        val Symbols = listOf("⋯", "✓", "↻", "⇄", "⌘", "⏎")
    }
}
