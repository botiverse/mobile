package build.raft.app.text

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import build.raft.designsystem.text.RaftAutospaceGapEm
import build.raft.designsystem.text.raftAutospacedOrNull
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RobolectricTestRunner

/**
 * CJK/Latin auto spacing laid out by Android's Minikin (#proj-mobile:#625): with auto spacing on,
 * the letters of a word and the digits of a number sit exactly where they sit with it off, and
 * the room at each boundary grows by about one gap (exactly one where the spacing allows,
 * RaftAutospace.kt).
 *
 * Checked two ways: the cursor positions [Paragraph.getBoundingBox] reports (Android 14; Android
 * 15 reports the character after a letter-spaced one half its spacing early, though it draws it
 * in the right place), and the ink each character draws, found by painting it red (14 and 15).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RaftAutospaceAndroidLayoutTest {
    @Test
    @Config(sdk = [34])
    fun lettersInsideAWordKeepTheirCursorPositions() {
        Samples.forEach { text ->
            val off = layout(AnnotatedString(text))
            val on = layout(spaced(text))
            words(text).forEach { word ->
                val offStart = off.getBoundingBox(word.first).left
                val onStart = on.getBoundingBox(word.first).left
                for (i in word) {
                    val moved = (on.getBoundingBox(i).left - onStart) - (off.getBoundingBox(i).left - offStart)
                    assertTrue(abs(moved) < 0.5f, "$text: '${text[i]}' in ${text.substring(word.first, word.last + 1)} moved $moved px")
                }
            }
        }
    }

    @Test
    @Config(sdk = [34])
    fun lettersInsideAWordKeepTheirInkOnAndroid14() = assertInk()

    @Test
    @Config(sdk = [35])
    fun lettersInsideAWordKeepTheirInkOnAndroid15() = assertInk()

    private fun assertInk() {
        val gap = FontPx * RaftAutospaceGapEm
        Samples.forEach { text ->
            val spaced = spaced(text)
            fun offInk(i: Int) = inkLeft(AnnotatedString(text), i)
            fun onInk(i: Int) = inkLeft(spaced, i)
            words(text).forEach { word ->
                val name = text.substring(word.first, word.last + 1)
                for (i in word) {
                    if (text[i] == '.') continue
                    val moved = (onInk(i) - onInk(word.first)) - (offInk(i) - offInk(word.first))
                    assertTrue(abs(moved) <= 1, "$text: '${text[i]}' in $name moved $moved px")
                }
                // The room at the word's edges beside an ideograph: about one gap more.
                if (word.first > 0 && isIdeograph(text[word.first - 1])) {
                    val grew = (onInk(word.first) - onInk(word.first - 1)) - (offInk(word.first) - offInk(word.first - 1))
                    assertTrue(grew >= gap * 0.5f - 1 && grew <= gap * 1.5f + 1, "$text: before $name grew $grew px, gap $gap")
                }
                if (word.last + 1 < text.length && isIdeograph(text[word.last + 1])) {
                    val grew = (onInk(word.last + 1) - onInk(word.last)) - (offInk(word.last + 1) - offInk(word.last))
                    assertTrue(grew >= gap * 0.5f - 1 && grew <= gap * 1.5f + 1, "$text: after $name grew $grew px, gap $gap")
                }
            }
        }
    }

    private fun spaced(text: String): AnnotatedString = requireNotNull(raftAutospacedOrNull(text)) { "$text has no boundary" }

    private fun layout(text: AnnotatedString, spans: List<AnnotatedString.Range<SpanStyle>> = text.spanStyles): Paragraph =
        Paragraph(
            text = text.text,
            style = TextStyle(fontSize = FontPx.sp, color = Color.Black),
            width = 5000f,
            density = Density(1f),
            fontFamilyResolver = createFontFamilyResolver(RuntimeEnvironment.getApplication()),
            spanStyles = spans,
        )

    /** The leftmost column where character [index] of [text] draws ink. */
    private fun inkLeft(text: AnnotatedString, index: Int): Int {
        val paragraph = layout(text, text.spanStyles + AnnotatedString.Range(SpanStyle(color = Color.Red), index, index + 1))
        val bitmap = ImageBitmap(paragraph.width.toInt().coerceAtMost(3000), paragraph.height.toInt() + 4)
        val canvas = Canvas(bitmap)
        paragraph.paint(canvas)
        val pixels = bitmap.toPixelMap()
        for (x in 0 until pixels.width) {
            for (y in 0 until pixels.height) {
                val c = pixels[x, y]
                if (c.alpha > 0.5f && c.red > 0.6f && c.green < 0.45f && c.blue < 0.45f) return x
            }
        }
        error("$text: no ink for '${text.text[index]}'")
    }

    private companion object {
        const val FontPx = 80f
        val Samples = listOf("用AI修了3个bug", "iOS和Android", "1.40版本", "运行再看里的Raft说明。", "中文abc中文")

        fun isIdeograph(c: Char): Boolean = c.code in 0x3040..0x30FF || c.code in 0x4E00..0x9FFF || c.code in 0xAC00..0xD7A3

        fun isLatin(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

        /** Words and numbers of two or more characters ("1.40" whole). */
        fun words(text: String): List<IntRange> {
            fun inWord(i: Int) = isLatin(text[i]) || (text[i] == '.' && i > 0 && i + 1 < text.length && text[i - 1].isDigit() && text[i + 1].isDigit())
            val words = ArrayList<IntRange>()
            var i = 0
            while (i < text.length) {
                if (!inWord(i)) {
                    i++
                    continue
                }
                var j = i
                while (j + 1 < text.length && inWord(j + 1)) j++
                if (j > i) words += i..j
                i = j + 1
            }
            return words
        }
    }
}
