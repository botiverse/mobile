package build.raft.designsystem.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** CJK/Latin auto spacing (#proj-mobile:#625): web `text-autospace: normal`, drawn as letter spacing. */
class RaftAutospaceTest {
    private fun cls(text: String): RaftAutospaceClass? {
        val high = text[0]
        val cp = if (high.isHighSurrogate()) ((high.code - 0xD800) shl 10) + (text[1].code - 0xDC00) + 0x10000 else high.code
        return raftAutospaceClassOf(cp)
    }

    private fun span(start: Int, end: Int, halfGaps: Int) = RaftAutospaceSpan(start, end, halfGaps * RaftAutospaceGapEm / 2f)

    @Test
    fun cjkLettersAreTheIdeographSide() {
        // Han (BMP and plane 2), kana with the prolonged sound mark and iteration marks, Hangul,
        // Bopomofo, 々 and 〇.
        listOf("汉", "字", "𠀋", "か", "カ", "ー", "ゝ", "한", "ㄅ", "々", "〇").forEach {
            assertEquals(RaftAutospaceClass.Ideograph, cls(it), it)
        }
    }

    @Test
    fun latinLettersAndDigitsAreTheOtherSide() {
        listOf("a", "Z", "0", "9", "é", "ß", "Ж", "α").forEach { assertEquals(RaftAutospaceClass.Alnum, cls(it), it) }
    }

    @Test
    fun punctuationSpacesSymbolsFullWidthAndEmojiTakeNoPart() {
        // CJK and ASCII punctuation, spaces, full-width letters and digits, half-width katakana,
        // symbols, emoji and the object replacement character of an inline chip.
        listOf("、", "。", "「", "・", "，", ".", "-", " ", "　", "Ａ", "ｚ", "０", "ｱ", "@", "#", "😀", "￼", "​").forEach {
            assertNull(cls(it), it)
        }
    }

    @Test
    fun skiaPutsTheWholeGapAfterTheCharacterBeforeEachBoundary() {
        assertEquals(listOf(span(0, 1, 2), span(2, 3, 2)), raftAutospaceSpans("用AI做", centered = false))
        assertEquals(listOf(span(1, 2, 2), span(4, 5, 2)), raftAutospaceSpans("中文abc中文", centered = false))
        assertEquals(listOf(span(4, 5, 2)), raftAutospaceSpans("かなカナーabc", centered = false))
        assertEquals(listOf(span(1, 2, 2)), raftAutospaceSpans("한글abc", centered = false))
    }

    @Test
    fun androidGivesEveryBoundaryExactlyOneGap() {
        // Minikin draws half of a character's spacing on each side: a boundary gets half of each
        // neighbour's. Check every boundary sums to one gap, whatever the split chosen.
        listOf("用AI做", "我用AI做事", "第2个", "中文abc中文", "版本1.40发布", "中ab", "ab中", "a中b中c").forEach { text ->
            val spans = raftAutospaceSpans(text, centered = true)
            val spacing = FloatArray(text.length)
            spans.forEach { spacing[it.start] = it.extraEm }
            for (i in 0 until text.length - 1) {
                val left = raftAutospaceClassOf(text[i].code)
                val right = raftAutospaceClassOf(text[i + 1].code)
                if (left != null && right != null && left != right) {
                    assertEquals(RaftAutospaceGapEm, (spacing[i] + spacing[i + 1]) / 2f, "$text at $i")
                }
            }
        }
    }

    @Test
    fun androidKeepsShortLatinWordsAndSingleDigitsTight() {
        // A digit between two ideographs carries both halves itself: nothing spills.
        assertEquals(listOf(span(1, 2, 4)), raftAutospaceSpans("第2个", centered = true))
        // "AI" between ideographs: the spacing goes mostly to the ideographs, A|I gets the least.
        assertEquals(listOf(span(1, 2, 3), span(2, 3, 1), span(3, 4, 1), span(4, 5, 3)), raftAutospaceSpans("我用AI做事", centered = true))
        // Long runs on both sides share the rest evenly: 1/16 em inside each.
        assertEquals(listOf(span(1, 2, 2), span(2, 3, 2), span(4, 5, 2), span(5, 6, 2)), raftAutospaceSpans("中文abc中文", centered = true))
        // A line never starts with a whole half-gap indent; the end of a text is free.
        assertEquals(listOf(span(2, 3, 4)), raftAutospaceSpans("ab中", centered = true))
    }

    @Test
    fun existingSpacesAndPunctuationMeanNoExtraGap() {
        listOf("Hello 世界", "中文，English", "中文 English", "ｗｉｆｉ連接", "「Raft」", "只有中文", "only latin 123").forEach {
            assertTrue(raftAutospaceSpans(it, centered = false).isEmpty(), it)
            assertTrue(raftAutospaceSpans(it, centered = true).isEmpty(), it)
        }
    }

    @Test
    fun aCombiningMarkBelongsToTheCharacterBeforeIt() {
        // é written as e + U+0301: the span covers both, and the mark does not end the Latin run.
        assertEquals(listOf(span(0, 2, 2)), raftAutospaceSpans("é中", centered = false))
        assertEquals(listOf(span(0, 1, 2)), raftAutospaceSpans("中éx", centered = false))
        // A Han ideographic variation sequence (U+E0100) stays one character.
        assertEquals(listOf(span(0, 3, 2)), raftAutospaceSpans("葛󠄀a", centered = false))
    }

    @Test
    fun emojiBesideCjkDrawsNoGap() {
        assertEquals(listOf(span(2, 3, 2)), raftAutospaceSpans("😀中a", centered = false))
        assertTrue(raftAutospaceSpans("中😀a", centered = false).isEmpty())
    }

    @Test
    fun theTextLinksAndAnnotationsStayAsWritten() {
        val text =
            buildAnnotatedString {
                append("看")
                withLink(LinkAnnotation.Url("https://raft.build")) { append("Raft") }
                append("的")
                pushStringAnnotation("raft.build.markdown.mention", "u1")
                append("@Lagoon")
                pop()
            }
        val spaced = text.withRaftAutospace(0f, { false }, null, centered = false)
        assertEquals(text.text, spaced.text)
        assertEquals(text.getLinkAnnotations(0, text.length), spaced.getLinkAnnotations(0, spaced.length))
        assertEquals(text.getStringAnnotations(0, text.length), spaced.getStringAnnotations(0, spaced.length))
        // 看|R and t|的 get a gap; @ ends the run, so 的|@ and 的|L get none.
        assertEquals(
            listOf(AnnotatedString.Range(SpanStyle(letterSpacing = 0.125.em), 0, 1), AnnotatedString.Range(SpanStyle(letterSpacing = 0.125.em), 4, 5)),
            spaced.spanStyles,
        )
    }

    @Test
    fun codeKeepsNoGapLikeWebNoAutospace() {
        val text =
            buildAnnotatedString {
                append("运行")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append("npm") }
                append("命令")
            }
        assertSame(text, text.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, null, centered = false))
        val tagged =
            buildAnnotatedString {
                append("运行")
                pushStringAnnotation("code", "")
                append("npm")
                pop()
                append("和go")
            }
        val spaced = tagged.withRaftAutospace(0f, { false }, "code", centered = false)
        assertEquals(listOf(AnnotatedString.Range(SpanStyle(letterSpacing = 0.125.em), 5, 6)), spaced.spanStyles)
    }

    @Test
    fun textWithoutBoundaryIsReturnedAsIs() {
        val plain = AnnotatedString("English only, 中文只有")
        assertSame(plain, plain.withRaftAutospace(0f, { false }, null, centered = true))
        assertNull(raftAutospacedOrNull("纯中文", 0f, centered = false))
    }

    @Test
    fun theGapAddsToTheStylesOwnLetterSpacing() {
        assertEquals(0.02f, raftAutospaceBaseEm(16.sp, 0.02.em))
        assertEquals(0.05f, raftAutospaceBaseEm(16.sp, 0.8.sp))
        assertEquals(0f, raftAutospaceBaseEm(16.sp, androidx.compose.ui.unit.TextUnit.Unspecified))
        val spaced = raftAutospacedOrNull("中a", 0.02f, centered = false)
        assertEquals((0.02f + RaftAutospaceGapEm).em, spaced?.spanStyles?.single()?.item?.letterSpacing)
    }
}
