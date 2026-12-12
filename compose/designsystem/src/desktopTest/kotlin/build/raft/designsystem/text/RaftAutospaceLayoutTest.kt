package build.raft.designsystem.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * CJK/Latin auto spacing laid out by Skia (iOS, desktop; #proj-mobile:#625): the letters of a
 * word or number keep their positions, and each boundary adds exactly one gap.
 */
class RaftAutospaceLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
    private val style = TextStyle(fontSize = 40.sp)
    private val gapPx = 40f * RaftAutospaceGapEm

    private fun layouts(text: String): Pair<TextLayoutResult, TextLayoutResult> {
        val spaced = raftAutospacedOrNull(text, 0f, centered = false)
        requireNotNull(spaced) { "$text has no boundary" }
        return measurer.measure(AnnotatedString(text), style) to measurer.measure(spaced, style)
    }

    @Test
    fun lettersInsideAWordOrNumberKeepTheirPositions() {
        RaftAutospaceLayoutSamples.forEach { text ->
            val (off, on) = layouts(text)
            raftAutospaceSampleWords(text).forEach { word ->
                val offStart = off.getBoundingBox(word.first).left
                val onStart = on.getBoundingBox(word.first).left
                for (i in word) {
                    assertEquals(off.getBoundingBox(i).left - offStart, on.getBoundingBox(i).left - onStart, 0.01f, "$text: '${text[i]}' in ${text.substring(word.first, word.last + 1)}")
                }
            }
        }
    }

    @Test
    fun eachBoundaryAddsOneGap() {
        RaftAutospaceLayoutSamples.forEach { text ->
            val (off, on) = layouts(text)
            raftAutospaceSampleWords(text).forEach { word ->
                val boundaries = raftAutospaceSampleBoundariesBefore(text, word.first)
                val shift = on.getBoundingBox(word.first).left - off.getBoundingBox(word.first).left
                assertEquals(boundaries * gapPx, shift, 0.01f, "$text: ${text.substring(word.first, word.last + 1)}")
            }
        }
    }
}

/** Mixed text measured on both engines. */
internal val RaftAutospaceLayoutSamples = listOf("用AI修了3个bug", "iOS和Android", "1.40版本", "运行再看里的Raft说明。", "中文abc中文")

/** The words and numbers of [text] of two or more characters ("1.40" whole), as index ranges. */
internal fun raftAutospaceSampleWords(text: String): List<IntRange> {
    fun inWord(i: Int): Boolean =
        raftAutospaceClassOf(text[i].code) == RaftAutospaceClass.Alnum ||
            (text[i] == '.' && i > 0 && i + 1 < text.length && text[i - 1].isDigit() && text[i + 1].isDigit())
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

/** How many CJK/Latin boundaries come before [index] in [text]. */
internal fun raftAutospaceSampleBoundariesBefore(text: String, index: Int): Int =
    (1..index).count { i ->
        val left = raftAutospaceClassOf(text[i - 1].code)
        val right = raftAutospaceClassOf(text[i].code)
        left != null && right != null && left != right
    }
