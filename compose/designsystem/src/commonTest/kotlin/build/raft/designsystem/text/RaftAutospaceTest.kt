package build.raft.designsystem.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** CJK/Latin auto spacing (#proj-mobile:#625): web `text-autospace: normal`, drawn as letter spacing. */
class RaftAutospaceTest {
    @BeforeTest
    fun resetCache() {
        clearRaftAutospaceCacheForTest()
    }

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

    /** The room Minikin draws before each character and after the last, in gaps, from [spans]. */
    private fun centeredRooms(text: String, spans: List<RaftAutospaceSpan>): FloatArray {
        val spacing = FloatArray(text.length)
        spans.forEach { span -> for (i in span.start until span.end) spacing[i] = span.extraEm / RaftAutospaceGapEm }
        return FloatArray(text.length + 1) { i ->
            (if (i < text.length) spacing[i] / 2f else 0f) + (if (i > 0) spacing[i - 1] / 2f else 0f)
        }
    }

    private val mixed =
        listOf(
            "用AI修了3个bug，iOS和Android都发布了1.40版本。",
            "Raft 1.40版本：iOS和Android",
            "运行再看里的Raft说明。",
            "かなとEnglishの間、한글과Latin 사이",
            "中文abc中文",
            "我用AI做事",
            "第2个",
            "版本1.40发布",
            "a中b中c",
            "这是一个很长的中文句子里面有一个English单词然后又是很长的一段中文内容没有标点",
        )

    @Test
    fun androidNeverSpacesALetterOrDigitInsideAWordOrNumber() {
        // Minikin draws half of a character's spacing before it: a span on a letter with a Latin
        // neighbour would open a gap inside the word ("b u g"), and cut its kerning.
        for (trimmed in listOf(false, true)) mixed.forEach { text ->
            raftAutospaceSpans(text, centered = true, lineStartTrimmed = trimmed).forEach { span ->
                val cls = raftAutospaceClassOf(text[span.start].code)
                assertTrue(cls != null, "$text: span on '${text[span.start]}'")
                if (cls == RaftAutospaceClass.Alnum) {
                    assertEquals(RaftAutospaceClass.Ideograph, raftAutospaceClassOf(text[span.start - 1].code), "$text at ${span.start}")
                    assertEquals(RaftAutospaceClass.Ideograph, raftAutospaceClassOf(text[span.end].code), "$text at ${span.start}")
                }
            }
            // Every room inside a word or number is untouched.
            val rooms = centeredRooms(text, raftAutospaceSpans(text, centered = true, lineStartTrimmed = trimmed))
            for (i in 1 until text.length) {
                if (raftAutospaceClassOf(text[i - 1].code) == RaftAutospaceClass.Alnum && raftAutospaceClassOf(text[i].code) == RaftAutospaceClass.Alnum) {
                    assertEquals(0f, rooms[i], "$text before $i")
                }
            }
        }
    }

    @Test
    fun androidGapsComeFromTheIdeographsSpacing() {
        // One ideograph between two words carries the whole gap on each side: exact.
        assertEquals(listOf(span(3, 4, 4)), raftAutospaceSpans("iOS和Android", centered = true, lineStartTrimmed = false))
        // So does a digit between two ideographs.
        assertEquals(listOf(span(1, 2, 4)), raftAutospaceSpans("第2个", centered = true, lineStartTrimmed = false))
        // At the end of the text the trailing half is free.
        assertEquals(listOf(span(2, 3, 4)), raftAutospaceSpans("ab中", centered = true, lineStartTrimmed = false))
        // Android 15+ drops the half before a line's first character: the start is free too.
        assertEquals(listOf(span(0, 1, -4), span(1, 2, 4)), raftAutospaceSpans("中文abc", centered = true, lineStartTrimmed = true))
        assertEquals(listOf(span(0, 1, 4)), raftAutospaceSpans("用AI", centered = true, lineStartTrimmed = true))
        // Where a segment can't be exact (an even run between two words, a run at the start of a
        // line), every boundary still gets most of its gap and nothing inside a run gets more.
        mixed.forEach { text ->
            val rooms = centeredRooms(text, raftAutospaceSpans(text, centered = true, lineStartTrimmed = false))
            for (i in 1 until text.length) {
                val left = raftAutospaceClassOf(text[i - 1].code)
                val right = raftAutospaceClassOf(text[i].code)
                if (left != null && right != null && left != right) {
                    assertTrue(rooms[i] in 0.5f..1.5f, "$text: boundary before $i gets ${rooms[i]} gaps")
                } else if (left == RaftAutospaceClass.Ideograph && right == RaftAutospaceClass.Ideograph) {
                    assertTrue(rooms[i] in -0.5f..1f, "$text: ${text[i - 1]}${text[i]} gets ${rooms[i]} gaps")
                }
            }
            // Never an outdent at the start of the text.
            assertTrue(rooms[0] >= 0f, "$text starts at ${rooms[0]} gaps")
        }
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
    fun theGapAddsToASpansOwnLetterSpacing() {
        val text =
            buildAnnotatedString {
                withStyle(SpanStyle(letterSpacing = 0.05.em)) { append("中") }
                append("a")
            }
        val spaced = text.withRaftAutospace(0.02f, { false }, null, centered = false)
        assertEquals((0.05f + RaftAutospaceGapEm).em, spaced.spanStyles.last().item.letterSpacing)
    }

    /** How many boundaries [text] gets, as the Skia (trailing) spans count them. */
    private fun gaps(text: String, chinese: Boolean): Int =
        raftAutospaceSpans(text, centered = false, chinese = chinese).size

    @Test
    fun matchesWhatChromeDraws() {
        // Measured in Chrome 160 (headless shell), 16px, `text-autospace: normal` against
        // `no-autospace`, one 2px (1/8 em) gap per boundary: (lang, text, gaps).
        listOf(
            Triple("zh", "中a", 1), Triple("en", "中a", 1),
            Triple("zh", "中,中", 2), Triple("en", "中,中", 0),
            Triple("zh", "100%的", 1), Triple("en", "100%的", 0),
            Triple("zh", "中!", 1), Triple("zh", "中§", 1), Triple("zh", "中·", 0),
            Triple("zh", "ꀀa", 1), Triple("zh", "中𞤀", 1), Triple("zh", "中𐐀", 1), Triple("zh", "中а", 1),
            Triple("zh", "中e\u0301中", 2), Triple("zh", "中𖿠a", 1),
            Triple("zh", "中 a", 0), Triple("zh", "中、a", 0), Triple("zh", "中Ａ", 0),
        ).forEach { (lang, text, expected) -> assertEquals(expected, gaps(text, chinese = lang == "zh"), "$lang $text") }
    }

    @Test
    fun yiTangutKhitanAndNushuAreTheIdeographSideAsInChrome() {
        listOf("ꀀ", "ꒌ", "𗀀", "𖿠", "𘴀", "𛅰").forEach { assertEquals(RaftAutospaceClass.Ideograph, cls(it), it) }
    }

    @Test
    fun lettersAboveTheBmpAreTheLatinSide() {
        // Adlam, Deseret, Osage and a mathematical bold A; the math nabla (a symbol) is not.
        listOf("𞤀", "𐐀", "𐒰", "𝐀").forEach { assertEquals(RaftAutospaceClass.Alnum, cls(it), it) }
        assertNull(cls("𝛁"))
    }

    @Test
    fun aCombiningMarkAboveTheBmpBelongsToTheCharacterBeforeIt() {
        // Adlam letter + Adlam vowel length mark (U+1E944): one character, the span covers both.
        assertTrue(isRaftAutospaceMark(0x1E944))
        assertEquals(listOf(span(0, 4, 2)), raftAutospaceSpans("𞤀𞥄中", centered = false))
    }

    @Test
    fun narrowPunctuationIsTheLatinSideOnlyInChinese() {
        listOf(",", ".", ":", ";", "!", "?", "%", "#", "&", "@", "\\").forEach {
            assertNull(raftAutospaceClassOf(it[0].code), it)
            assertEquals(RaftAutospaceClass.Alnum, raftAutospaceClassOf(it[0].code, chinese = true), it)
        }
        // Left out of UTR #59 Conditional, and full-width or CJK punctuation: never a side.
        listOf("\"", "'", "*", "/", "·", "…", "，", "。", "、", "-", "(").forEach {
            assertNull(raftAutospaceClassOf(it[0].code, chinese = true), it)
        }
        val text = AnnotatedString("你好,Raft的@Lagoon")
        assertEquals(listOf(6), text.withRaftAutospace(0f, { false }, null, centered = false).spanStyles.map { it.start })
        // In Chinese 好|, and 的|@ get a gap too: the comma and the @ are the Latin side (, and R get none).
        assertEquals(
            listOf(1, 6, 7),
            text.withRaftAutospace(0f, { false }, null, centered = false, chinese = true).spanStyles.map { it.start },
        )
    }

    @Test
    fun theGapAddsToTheStylesOwnLetterSpacing() {
        assertEquals(0.02f, raftAutospaceBaseEm(16.sp, 0.02.em))
        assertEquals(0.05f, raftAutospaceBaseEm(16.sp, 0.8.sp))
        assertEquals(0f, raftAutospaceBaseEm(16.sp, androidx.compose.ui.unit.TextUnit.Unspecified))
        val spaced = raftAutospacedOrNull("中a", 0.02f, centered = false)
        assertEquals((0.02f + RaftAutospaceGapEm).em, spaced?.spanStyles?.single()?.item?.letterSpacing)
    }

    @Test
    fun fastClassifierMatchesReferenceAcrossAllBmpCodePointsAndSupplementarySamples() {
        for (cp in 0..0xFFFF) {
            assertEquals(
                isRaftAutospaceMarkReferenceForTest(cp),
                isRaftAutospaceMark(cp),
                "mark mismatch at U+${cp.toString(16)}",
            )
            assertEquals(
                raftAutospaceClassOfReferenceForTest(cp, chinese = false),
                raftAutospaceClassOf(cp, chinese = false),
                "non-zh class mismatch at U+${cp.toString(16)}",
            )
            assertEquals(
                raftAutospaceClassOfReferenceForTest(cp, chinese = true),
                raftAutospaceClassOf(cp, chinese = true),
                "zh class mismatch at U+${cp.toString(16)}",
            )
        }
        val supplementary =
            intArrayOf(
                0x10000, 0x101FD, 0x10400, 0x16FE0, 0x17000, 0x1B170,
                0x1D400, 0x1E900, 0x1E944, 0x1E95E, 0x1F600, 0x20000, 0x3FFFD, 0xE0100,
            )
        for (cp in supplementary) {
            assertEquals(isRaftAutospaceMarkReferenceForTest(cp), isRaftAutospaceMark(cp), "supp mark U+${cp.toString(16)}")
            assertEquals(raftAutospaceClassOfReferenceForTest(cp, false), raftAutospaceClassOf(cp, false), "supp non-zh U+${cp.toString(16)}")
            assertEquals(raftAutospaceClassOfReferenceForTest(cp, true), raftAutospaceClassOf(cp, true), "supp zh U+${cp.toString(16)}")
        }
    }

    @Test
    fun pureLatinAndPureCjkFastSkipWithoutPollutingCache() {
        clearRaftAutospaceCacheForTest()
        val shortNonMixed =
            listOf(
                "",
                "a",
                "中",
                "Hello world 12345 — pure ASCII & Latin!",
                "11:23 AM",
                "https://raft.build/channels/perf-cjk-mix",
                "这是一段纯中文消息，没有任何英文或数字，包含全角标点：！（）《》。",
                "日本語のひらがなとカタカナと漢字だけの文章。",
                "한국어만 있는 문장입니다.",
                "中文 English 123 之间已有空格",
            )
        shortNonMixed.forEach { sample ->
            assertFalse(hasRaftAutospaceBoundary(sample, chinese = false), sample)
            assertNull(raftAutospacedOrNull(sample, 0f, centered = true, chinese = false), sample)
            assertNull(raftAutospacedOrNull(sample, 0f, centered = false, chinese = false), sample)
            val annotated = AnnotatedString(sample)
            assertSame(annotated, annotated.withRaftAutospace(0f, { false }, null, centered = true, chinese = false), sample)
        }
        assertEquals(0, raftAutospaceCacheSizeForTest())
    }

    @Test
    fun longNonBoundaryTextCachesEmptyPlanAfterFirstScan() {
        clearRaftAutospaceCacheForTest()
        val longPureLatin = "Hello world from Raft mobile performance benchmark 12345. ".repeat(10)
        val longPureCjk = "这是一段很长的纯中文测试消息，用来验证长文本快路径和空计划缓存行为。".repeat(12)
        assertTrue(longPureLatin.length >= 256)
        assertTrue(longPureCjk.length >= 256)

        assertNull(raftAutospacedOrNull(longPureLatin, 0f, centered = true, chinese = false))
        assertEquals(1, raftAutospaceCacheSizeForTest())
        assertNull(raftAutospacedOrNull(longPureLatin, 0f, centered = true, chinese = false))
        assertEquals(1, raftAutospaceCacheSizeForTest())

        assertNull(raftAutospacedOrNull(longPureCjk, 0f, centered = true, chinese = false))
        assertEquals(2, raftAutospaceCacheSizeForTest())
        val annotated = AnnotatedString(longPureCjk)
        assertSame(annotated, annotated.withRaftAutospace(0f, { false }, null, centered = true, chinese = false))
        assertEquals(2, raftAutospaceCacheSizeForTest())
    }

    @Test
    fun plainAnnotatedPrewarmAndMeasureShareCacheWithKeyIsolation() {
        clearRaftAutospaceCacheForTest()
        val sample = "用AI修了3个bug，iOS和Android都发布了1.40版本。"
        val autospace = RaftTextAutospace(chinese = false)
        assertTrue(autospace.prewarm(sample))
        val sizeAfterPrewarm = raftAutospaceCacheSizeForTest()
        assertEquals(1, sizeAfterPrewarm)

        // Plain zero-base lookup returns the exact cached AnnotatedString instance.
        val firstPlain = raftAutospacedOrNull(sample, 0f, chinese = false)
        val secondPlain = raftAutospacedOrNull(sample, 0f, chinese = false)
        assertNotNull(firstPlain)
        assertSame(firstPlain, secondPlain)
        assertEquals(sizeAfterPrewarm, raftAutospaceCacheSizeForTest())

        // spacedForMeasure hits the same cached instance.
        val measured = autospace.spacedForMeasure(sample, TextStyle(fontSize = 16.sp))
        assertSame(firstPlain, measured)
        assertEquals(sizeAfterPrewarm, raftAutospaceCacheSizeForTest())

        // AnnotatedString with fresh links shares the cached span plan and reuses SpanStyle singletons.
        val rich =
            buildAnnotatedString {
                append("用AI修了3个bug，")
                withLink(LinkAnnotation.Url("https://raft.build")) { append("iOS") }
                append("和Android都发布了1.40版本。")
            }
        val spacedRich = rich.withRaftAutospace(0f, { false }, null, chinese = false)
        assertEquals(firstPlain.spanStyles, spacedRich.spanStyles)
        assertSame(firstPlain.spanStyles.first().item, spacedRich.spanStyles.first().item)
        assertEquals(sizeAfterPrewarm, raftAutospaceCacheSizeForTest())

        // Chinese locale is isolated from non-Chinese in the cache.
        val zhSample = "你好,Raft"
        val nonZh = raftAutospacedOrNull(zhSample, 0f, centered = false, chinese = false)
        val zh = raftAutospacedOrNull(zhSample, 0f, centered = false, chinese = true)
        assertNull(nonZh)
        assertNotNull(zh)
        assertEquals(listOf(1), zh.spanStyles.map { it.start })

        // Different code-exclusion ranges on the same text are isolated in the cache.
        val plainMixed = AnnotatedString("运行npm和go")
        val codedMixed =
            buildAnnotatedString {
                append("运行")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append("npm") }
                append("和go")
            }
        val plainResult = plainMixed.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, null, centered = false)
        val codedResult = codedMixed.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, null, centered = false)
        assertEquals(listOf(1, 4, 5), plainResult.spanStyles.map { it.start })
        assertEquals(listOf(5), codedResult.spanStyles.filter { it.item.fontFamily == null }.map { it.start })
    }

    @Test
    fun overlappingCodeRangesAndFullCodeExclusionMatchCallbackSemantics() {
        val text =
            buildAnnotatedString {
                append("运行")
                pushStringAnnotation("code", "")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append("npm") }
                append("123")
                pop()
                append("再看")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append("go") }
                append("和Rust")
            }
        val spacedCentered = text.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, "code", centered = true)
        val spacedTrailing = text.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, "code", centered = false)
        // Only "和|R" (index 12) is outside code.
        assertEquals(listOf(12), spacedTrailing.spanStyles.filter { it.item.letterSpacing.isEm }.map { it.start })
        assertTrue(spacedCentered.spanStyles.any { it.item.letterSpacing.isEm })

        // Entire string inside code returns the exact same AnnotatedString instance.
        val allCode =
            buildAnnotatedString {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append("用AI修了3个bug") }
            }
        assertSame(allCode, allCode.withRaftAutospace(0f, { it.fontFamily == FontFamily.Monospace }, null, centered = true))
    }

    @Test
    fun wholeTextAndPartialLetterSpacingSpansPreserveExactAddition() {
        // Single whole-text span with 0.sp (as MarkdownParagraph emits for root style) takes O(1) path.
        val wholeZero =
            buildAnnotatedString {
                withStyle(SpanStyle(fontSize = 16.sp, letterSpacing = 0.sp)) { append("中a") }
            }
        val wholeZeroSpaced = wholeZero.withRaftAutospace(0f, { false }, null, centered = false)
        assertEquals(RaftAutospaceGapEm.em, wholeZeroSpaced.spanStyles.last().item.letterSpacing)

        // Single whole-text span with explicit 0.04.em adds to gap.
        val wholeCustom =
            buildAnnotatedString {
                withStyle(SpanStyle(letterSpacing = 0.04.em)) { append("中a") }
            }
        val wholeCustomSpaced = wholeCustom.withRaftAutospace(0.01f, { false }, null, centered = false)
        assertEquals((0.04f + RaftAutospaceGapEm).em, wholeCustomSpaced.spanStyles.last().item.letterSpacing)

        // Multiple partial spans: last covering span wins, uncovered spans use baseLetterSpacingEm.
        val partial =
            buildAnnotatedString {
                withStyle(SpanStyle(letterSpacing = 0.03.em)) { append("中") }
                append("a")
                withStyle(SpanStyle(fontSize = 20.sp, letterSpacing = 1.sp)) { append("文") }
                append("b")
            }
        val partialSpaced = partial.withRaftAutospace(0.01f, { false }, null, centered = false)
        val gapStyles = partialSpaced.spanStyles.drop(2)
        assertEquals(3, gapStyles.size)
        assertEquals((0.03f + RaftAutospaceGapEm).em, gapStyles[0].item.letterSpacing) // 中|a
        assertEquals((0.01f + RaftAutospaceGapEm).em, gapStyles[1].item.letterSpacing) // a|文
        assertEquals((0.05f + RaftAutospaceGapEm).em, gapStyles[2].item.letterSpacing) // 文|b (1sp / 20sp = 0.05em)
    }

    @Test
    fun lruCacheCapsAtMaxEntriesAndOverlengthTextBypassesCache() {
        clearRaftAutospaceCacheForTest()
        for (i in 0 until 600) {
            assertNotNull(raftAutospacedOrNull("测试msg$i", 0f, centered = true))
        }
        assertEquals(512, raftAutospaceCacheSizeForTest())

        clearRaftAutospaceCacheForTest()
        val huge = "中a".repeat(9_000) // 18,000 chars > MaxCachedTextLength (16,384)
        val spacedHuge = raftAutospacedOrNull(huge, 0f, centered = false)
        assertNotNull(spacedHuge)
        assertEquals(17_999, spacedHuge.spanStyles.size)
        assertEquals(0, raftAutospaceCacheSizeForTest())
    }

    @Test
    fun benchmarkDenseMixedColdVsWarmAndFastSkip() {
        clearRaftAutospaceCacheForTest()
        val unit = "用AI修了3个bug并发布iOS和Android的1.40版本运行npm测试验证Raft性能指标"
        val denseMixed = unit.repeat(52).take(2257)
        val pureLatin = "The quick brown fox jumps over the lazy dog 1234567890. ".repeat(41).take(2257)
        val pureCjk = "这是一段用于性能验证的纯中文长文本消息内容，没有任何拉丁字母和阿拉伯数字。".repeat(65).take(2257)

        // Warm JIT lightly on unrelated strings, then clear cache.
        repeat(5) { raftAutospacedOrNull("热身warmup$it", 0f, centered = true) }
        clearRaftAutospaceCacheForTest()

        val coldMark = TimeSource.Monotonic.markNow()
        val coldCentered = raftAutospacedOrNull(denseMixed, 0f, centered = true)
        val coldUs = coldMark.elapsedNow().inWholeMicroseconds
        assertNotNull(coldCentered)

        val warmMark = TimeSource.Monotonic.markNow()
        repeat(100) {
            val hit = raftAutospacedOrNull(denseMixed, 0f, centered = true)
            assertSame(coldCentered, hit)
        }
        val warm100Us = warmMark.elapsedNow().inWholeMicroseconds

        val latinMark = TimeSource.Monotonic.markNow()
        repeat(100) { assertFalse(hasRaftAutospaceBoundary(pureLatin, chinese = false)) }
        val latin100Us = latinMark.elapsedNow().inWholeMicroseconds

        val cjkMark = TimeSource.Monotonic.markNow()
        repeat(100) { assertFalse(hasRaftAutospaceBoundary(pureCjk, chinese = false)) }
        val cjk100Us = cjkMark.elapsedNow().inWholeMicroseconds

        println(
            "RaftAutospaceBenchmark(2257c): coldCenteredUs=$coldUs " +
                "warm100Us=$warm100Us latinFastSkip100Us=$latin100Us cjkFastSkip100Us=$cjk100Us " +
                "spans=${coldCentered.spanStyles.size}",
        )
        assertTrue(coldCentered.spanStyles.isNotEmpty())
        assertTrue(warm100Us >= 0L && latin100Us >= 0L && cjk100Us >= 0L)
    }
}
