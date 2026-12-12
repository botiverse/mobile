package build.raft.designsystem.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified

/*
 * CJK/Latin auto spacing: the web's `text-autospace: normal` (raft-ui sets it on `:root` since
 * 0.108.0, with `no-autospace` on code, kbd, samp and pre). Where Chinese, Japanese or Korean meets a
 * Latin letter or a digit, a gap of 1/8 em is drawn. The gap is drawn, never inserted: the text,
 * what is copied or selected, link and mention ranges and every offset stay exactly as written.
 *
 * Mobile draws it with a `letterSpacing` span on the characters at each boundary, because that is
 * the only per-character advance Compose lets common code add. The two text engines spread that
 * spacing differently (checked in their sources):
 * - Skia's paragraph (iOS, desktop; `Run::addLetterSpacesEvenly`) adds it after the glyph, so
 *   1/8 em on the character before the boundary draws exactly the web's gap.
 * - Android's Minikin (`LayoutCore.cpp`) adds half before and half after every character, so no
 *   single span puts the whole gap on one side. [raftAutospaceSpans] chooses the spacing of the
 *   characters at the boundaries so that every boundary still gets exactly 1/8 em, and puts the
 *   half that has to go somewhere where it shows least: next to punctuation, a space or the end
 *   of the text first, else shared by the two runs (at most 1/16 em each in the usual case).
 */

/** The gap `text-autospace: normal` draws at each boundary: 1/8 em. */
const val RaftAutospaceGapEm: Float = 0.125f

/**
 * Auto spacing for the text below, or null for none. [isCode] tells code (a monospace span, which
 * keeps `no-autospace` as on the web) from prose.
 */
@Immutable
class RaftTextAutospace(val isCode: (SpanStyle) -> Boolean = { it.fontFamily == FontFamily.Monospace })

/**
 * Auto spacing in [RaftText] and the text that asks for it ([rememberRaftAutospaced]). Null (off)
 * by default: design-system previews, goldens and anything outside the app draw text as before;
 * the app provides it from its server flag and Appearance setting.
 */
val LocalRaftTextAutospace = staticCompositionLocalOf<RaftTextAutospace?> { null }

/**
 * Whether the platform's text engine spreads `letterSpacing` half before and half after each
 * character (Android) rather than after it (Skia: iOS, desktop).
 */
internal expect val raftLetterSpacingIsCentered: Boolean

/** Which side of a boundary a character is on; null for everything else (no gap, ends adjacency). */
internal enum class RaftAutospaceClass { Ideograph, Alnum }

/*
 * The ideograph side, as Chrome classes it (UTR #59 East_Asian_Spacing "Wide", which Chrome's
 * TextAutoSpace reads): code points whose Script or Script_Extensions is Han, Hiragana, Katakana,
 * Bopomofo or Hangul, less punctuation, symbols (other than modifier symbols), other numbers and
 * half-width forms, plus U+3013 GETA MARK. Derived from Unicode 17.0.0 (Scripts.txt,
 * ScriptExtensions.txt, EastAsianWidth.txt, UnicodeData.txt); a range may run over unassigned code
 * points, which never appear. Pairs of inclusive bounds, ascending.
 *
 * Compared with the web's own width helper (`autospaceGapPx` in workspaceStripLayout.ts, which
 * tests `\p{scx=Han}` and the like without the exclusions), CJK punctuation such as 、。「」・ and
 * the radicals are left out: Chrome draws no gap next to them, and the brief keeps punctuation in
 * the "other" class. Half-width katakana and Hangul (U+FF66-FFDC) are "other" as in Chrome.
 */
private val IdeographRanges =
    intArrayOf(
        0x02C7, 0x02C7, // ˇ (Bopomofo third tone)
        0x02C9, 0x02CB, // ˉˊˋ (Bopomofo tones)
        0x02D9, 0x02D9, // ˙ (Bopomofo light tone)
        0x02EA, 0x02EB, // Bopomofo yin/yang departing tone marks
        0x1100, 0x11FF, // Hangul Jamo
        0x3005, 0x3007, // 々 〆 〇
        0x3013, 0x3013, // 〓 GETA MARK
        0x3021, 0x3029, // Hangzhou numerals
        0x3031, 0x3035, // vertical kana repeat marks
        0x3038, 0x303C, // Hangzhou numerals 〸〹〺, 〻, 〼
        0x3041, 0x3096, // Hiragana
        0x309B, 0x309F, // ゛゜ゝゞゟ
        0x30A1, 0x30FA, // Katakana (not ゠ U+30A0, not ・ U+30FB)
        0x30FC, 0x318E, // ー ヽヾヿ, Bopomofo, Hangul Compatibility Jamo
        0x31A0, 0x31BF, // Bopomofo Extended
        0x31F0, 0x31FF, // Katakana Phonetic Extensions
        0x3400, 0x4DBF, // CJK Unified Ideographs Extension A
        0x4E00, 0x9FFF, // CJK Unified Ideographs
        0xA960, 0xA97C, // Hangul Jamo Extended-A
        0xAC00, 0xD7FB, // Hangul Syllables, Hangul Jamo Extended-B
        0xF900, 0xFAD9, // CJK Compatibility Ideographs
        0x16FE3, 0x16FE3, // 𖿣 old Chinese iteration mark
        0x16FF2, 0x16FF6, // Han-script additions in Ideographic Symbols and Punctuation
        0x1AFF0, 0x1B167, // Kana Extended-B, Kana Supplement, Kana Extended-A, Small Kana Extension
        0x20000, 0x3FFFD, // planes 2 and 3: CJK Unified Ideographs Extensions B and on, compatibility supplement
    )

/*
 * Letters and digits that are not the Latin side: Chrome's "Narrow" class leaves out full-width and
 * half-width forms and wide letters. Yi syllables (wide), full-width digits and Latin letters
 * (U+FF10-FF19, U+FF21-FF3A, U+FF41-FF5A, as the web helper), half-width katakana and Hangul.
 */
private val OtherLetterRanges =
    intArrayOf(
        0xA000, 0xA48C,
        0xFF10, 0xFF19,
        0xFF21, 0xFF3A,
        0xFF41, 0xFF5A,
        0xFF66, 0xFFDC,
    )

/** The math operators inside Mathematical Alphanumeric Symbols (∇ and ∂ in each style). */
private val MathAlphanumericOperators =
    intArrayOf(0x1D6C1, 0x1D6DB, 0x1D6FB, 0x1D715, 0x1D735, 0x1D74F, 0x1D76F, 0x1D789, 0x1D7A9, 0x1D7C3)

private fun IntArray.rangesContain(codePoint: Int): Boolean {
    var low = 0
    var high = size / 2 - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        when {
            codePoint < this[mid * 2] -> high = mid - 1
            codePoint > this[mid * 2 + 1] -> low = mid + 1
            else -> return true
        }
    }
    return false
}

/**
 * The side of a boundary [codePoint] is on. The Latin side is `\p{L}` or `\p{Nd}` outside the
 * ideograph ranges: in the Basic Multilingual Plane through [Char.isLetterOrDigit]; above it (where
 * common Kotlin has no character categories) only Mathematical Alphanumeric Symbols count, and
 * other supplementary letters (historic scripts) get no gap.
 */
internal fun raftAutospaceClassOf(codePoint: Int): RaftAutospaceClass? =
    when {
        IdeographRanges.rangesContain(codePoint) -> RaftAutospaceClass.Ideograph
        OtherLetterRanges.rangesContain(codePoint) -> null
        codePoint < 0x10000 -> if (codePoint.toChar().isLetterOrDigit()) RaftAutospaceClass.Alnum else null
        codePoint in 0x1D400..0x1D7FF && codePoint !in MathAlphanumericOperators -> RaftAutospaceClass.Alnum
        else -> null
    }

/**
 * A combining mark (`\p{M}`): it belongs to the character before it, so it is skipped when looking
 * for neighbours and gets the same spacing span as its base. Above the BMP only the variation
 * selectors supplement (ideographic variation sequences) is known.
 */
internal fun isRaftAutospaceMark(codePoint: Int): Boolean =
    if (codePoint < 0x10000) {
        when (codePoint.toChar().category) {
            CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
            else -> false
        }
    } else {
        codePoint in 0xE0100..0xE01EF
    }

/** Extra letter spacing, in em of the character's own font size, on `text[start, end)`. */
internal data class RaftAutospaceSpan(val start: Int, val end: Int, val extraEm: Float)

private fun CharSequence.codePointAt(index: Int): Int {
    val high = this[index]
    if (high.isHighSurrogate() && index + 1 < length) {
        val low = this[index + 1]
        if (low.isLowSurrogate()) return ((high.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
    }
    return high.code
}

private fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

/**
 * Whether [text] has at least one boundary: one scan, no allocation. Most text (no CJK, or no
 * Latin beside it) stops here.
 */
internal fun hasRaftAutospaceBoundary(text: CharSequence, isExcluded: ((Int) -> Boolean)? = null): Boolean {
    var previous: RaftAutospaceClass? = null
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        if (!isRaftAutospaceMark(codePoint)) {
            val cls = if (isExcluded != null && isExcluded(i)) null else raftAutospaceClassOf(codePoint)
            if (previous != null && cls != null && previous != cls) return true
            previous = cls
        }
        i += charCount(codePoint)
    }
    return false
}

/**
 * The letter-spacing spans that draw [text]'s gaps, or an empty list when it has none.
 * [isExcluded] marks offsets that take no part (code): they count as "other", as `no-autospace`
 * does. [centered] is the platform's spacing model ([raftLetterSpacingIsCentered]).
 */
internal fun raftAutospaceSpans(
    text: CharSequence,
    centered: Boolean = raftLetterSpacingIsCentered,
    isExcluded: ((Int) -> Boolean)? = null,
): List<RaftAutospaceSpan> {
    if (!hasRaftAutospaceBoundary(text, isExcluded)) return emptyList()
    val atoms = RaftAutospaceAtoms.of(text, isExcluded)
    return if (centered) atoms.centeredSpans() else atoms.trailingSpans()
}

/**
 * The text as a list of characters with their trailing combining marks ("atoms"): start, end and
 * class (0 other, 1 ideograph, 2 Latin side), plus whether a line starts before it.
 */
private class RaftAutospaceAtoms(
    val starts: IntArray,
    val ends: IntArray,
    val classes: IntArray,
    val lineStart: BooleanArray,
    val size: Int,
) {
    fun boundaryAfter(k: Int): Boolean =
        k + 1 < size && classes[k] != 0 && classes[k + 1] != 0 && classes[k] != classes[k + 1]

    /** Skia: the whole gap after the character before each boundary. */
    fun trailingSpans(): List<RaftAutospaceSpan> {
        val spans = ArrayList<RaftAutospaceSpan>()
        for (k in 0 until size) {
            if (boundaryAfter(k)) spans += RaftAutospaceSpan(starts[k], ends[k], RaftAutospaceGapEm)
        }
        return spans
    }

    /**
     * Android: spacing s on a character draws s/2 before and s/2 after it, so a boundary's gap is
     * half of each neighbour's spacing. Each chain of runs joined by boundaries (中文abc中文) is
     * solved on its own: every boundary gets exactly 1/8 em (its two characters' spacing adds up to
     * two gaps), and the half each character carries to its other side costs the square of its
     * size times where it lands ([runCost]). Spacing goes in half-gap steps from 0 to 2 gaps, chosen
     * by a small dynamic program over the chain's boundaries.
     */
    fun centeredSpans(): List<RaftAutospaceSpan> {
        val spacing = IntArray(size) // in half-gaps
        var k = 0
        while (k < size) {
            if (!boundaryAfter(k)) {
                k++
                continue
            }
            // The chain starts with the run that ends at atom k and goes on while boundaries follow.
            var chainStart = k
            while (chainStart > 0 && classes[chainStart - 1] == classes[k]) chainStart--
            var chainEnd = k + 1
            while (true) {
                while (chainEnd + 1 < size && classes[chainEnd + 1] == classes[chainEnd]) chainEnd++
                if (boundaryAfter(chainEnd)) chainEnd++ else break
            }
            solveChain(chainStart, chainEnd, spacing)
            k = chainEnd + 1
        }
        val spans = ArrayList<RaftAutospaceSpan>()
        for (i in 0 until size) {
            if (spacing[i] != 0) spans += RaftAutospaceSpan(starts[i], ends[i], spacing[i] * RaftAutospaceGapEm / 2f)
        }
        return spans
    }

    /** Atoms [from]..[to] (inclusive): two or more runs of one class each, joined by boundaries. */
    private fun solveChain(from: Int, to: Int, spacing: IntArray) {
        val runFirst = ArrayList<Int>()
        val runLast = ArrayList<Int>()
        var i = from
        while (i <= to) {
            runFirst += i
            while (i < to && classes[i + 1] == classes[i]) i++
            runLast += i
            i++
        }
        val m = runFirst.size
        val full = BoundaryHalfGaps
        // best[j][v]: least cost of runs 0..j when the last atom of run j (before boundary j) has v.
        val best = Array(m - 1) { LongArray(full + 1) { Long.MAX_VALUE } }
        val previous = Array(m - 1) { IntArray(full + 1) }
        for (v in 0..full) {
            val single = runFirst[0] == runLast[0]
            best[0][v] = runCost(runFirst[0], runLast[0], left = if (single) v else 0, right = v, firstRun = true, lastRun = false)
        }
        for (j in 1 until m - 1) {
            val single = runFirst[j] == runLast[j]
            for (v in 0..full) {
                for (u in 0..full) {
                    if (best[j - 1][u] == Long.MAX_VALUE) continue
                    val left = full - u
                    if (single && left != v) continue
                    val c = best[j - 1][u] + runCost(runFirst[j], runLast[j], left, v, firstRun = false, lastRun = false)
                    if (c < best[j][v]) {
                        best[j][v] = c
                        previous[j][v] = u
                    }
                }
            }
        }
        var least = Long.MAX_VALUE
        var x = 0
        val lastSingle = runFirst[m - 1] == runLast[m - 1]
        for (u in 0..full) {
            if (best[m - 2][u] == Long.MAX_VALUE) continue
            val left = full - u
            val c = best[m - 2][u] + runCost(runFirst[m - 1], runLast[m - 1], left, if (lastSingle) left else 0, firstRun = false, lastRun = true)
            if (c < least) {
                least = c
                x = u
            }
        }
        // Walk back: boundary j gives run j's last atom x and run j + 1's first atom the rest.
        for (j in m - 2 downTo 0) {
            spacing[runLast[j]] = x
            spacing[runFirst[j + 1]] = full - x
            if (j > 0) x = previous[j][x]
        }
    }

    /**
     * What a run's spacing costs away from its boundaries, in squared half-gaps (each side of a
     * character gets half its spacing): the gap(s) inside the run, weighted by its class, and for
     * the chain's first and last runs the side facing out of the chain, which borders a space,
     * punctuation or the end of the text (cheap) or the start of a line (an indent, dear). [left]
     * and [right] are the spacing of the run's first and last atom (one atom: the same value).
     */
    private fun runCost(first: Int, last: Int, left: Int, right: Int, firstRun: Boolean, lastRun: Boolean): Long {
        val inside = if (classes[first] == 2) WeightLatinRun else WeightCjkRun
        var cost =
            when (last - first) {
                0 -> 0L
                1 -> inside * (left + right).toLong() * (left + right) / 4
                else -> inside * (left.toLong() * left + right.toLong() * right) / 4
            }
        if (firstRun) cost += (if (lineStart[first]) WeightLineStart else WeightOutside) * left.toLong() * left / 4
        if (lastRun) cost += WeightOutside * right.toLong() * right / 4
        return cost
    }

    companion object {
        /** A boundary's two characters together carry two gaps (4 half-gaps): half of each lands on it. */
        const val BoundaryHalfGaps = 4

        // Where the half of a character's spacing that is not on its boundary lands, per squared half-gap.
        const val WeightOutside = 4L // beside a space, punctuation, code, or at the end of the text
        // Between two CJK characters: a little cheaper than inside a Latin word (each sits in a
        // full-width box), so a long run on each side shares the rest evenly (1/16 em each) and a
        // two-letter word between ideographs ("用AI做") stays tighter than the ideographs beside it.
        const val WeightCjkRun = 48L
        const val WeightLatinRun = 64L // inside a Latin word or number
        const val WeightLineStart = 64L // before the first character of a line: an indent

        fun of(text: CharSequence, isExcluded: ((Int) -> Boolean)?): RaftAutospaceAtoms {
            var capacity = 16
            var starts = IntArray(capacity)
            var ends = IntArray(capacity)
            var classes = IntArray(capacity)
            var lineStart = BooleanArray(capacity)
            var size = 0
            var atLineStart = true
            var i = 0
            while (i < text.length) {
                val codePoint = text.codePointAt(i)
                val count = charCount(codePoint)
                if (isRaftAutospaceMark(codePoint) && size > 0) {
                    ends[size - 1] = i + count
                } else {
                    if (size == capacity) {
                        capacity *= 2
                        starts = starts.copyOf(capacity)
                        ends = ends.copyOf(capacity)
                        classes = classes.copyOf(capacity)
                        lineStart = lineStart.copyOf(capacity)
                    }
                    val cls = if (isExcluded != null && isExcluded(i)) null else raftAutospaceClassOf(codePoint)
                    starts[size] = i
                    ends[size] = i + count
                    classes[size] =
                        when (cls) {
                            RaftAutospaceClass.Ideograph -> 1
                            RaftAutospaceClass.Alnum -> 2
                            null -> 0
                        }
                    lineStart[size] = atLineStart
                    size++
                    atLineStart = codePoint == '\n'.code || codePoint == 0x2028 || codePoint == 0x2029
                }
                i += count
            }
            return RaftAutospaceAtoms(starts, ends, classes, lineStart, size)
        }
    }
}

/**
 * A letter spacing in em of the text's font size: 0 when unspecified, or in sp without an sp font
 * size to relate it to. The gap spans add to it, since a span's letter spacing replaces the style's.
 */
fun raftAutospaceBaseEm(fontSize: TextUnit, letterSpacing: TextUnit): Float =
    when {
        !letterSpacing.isSpecified -> 0f
        letterSpacing.isEm -> letterSpacing.value
        letterSpacing.isSp && fontSize.isSp && fontSize.value > 0f -> letterSpacing.value / fontSize.value
        else -> 0f
    }

/**
 * This text with letter-spacing spans that draw its CJK/Latin gaps, or this same instance when it
 * has none. Only span styles are added: the characters, links, annotations and offsets are
 * unchanged. Spans [isCode] accepts, and ranges annotated with [codeAnnotationTag], take no part.
 * [baseLetterSpacingEm] is the letter spacing the text is laid out with ([raftAutospaceBaseEm]).
 */
fun AnnotatedString.withRaftAutospace(
    baseLetterSpacingEm: Float = 0f,
    isCode: (SpanStyle) -> Boolean = { it.fontFamily == FontFamily.Monospace },
    codeAnnotationTag: String? = null,
): AnnotatedString = withRaftAutospace(baseLetterSpacingEm, isCode, codeAnnotationTag, raftLetterSpacingIsCentered)

internal fun AnnotatedString.withRaftAutospace(
    baseLetterSpacingEm: Float,
    isCode: (SpanStyle) -> Boolean,
    codeAnnotationTag: String?,
    centered: Boolean,
): AnnotatedString {
    // Cheap exit before looking at spans: no boundary in the characters at all.
    if (!hasRaftAutospaceBoundary(text)) return this
    var code: BooleanArray? = null
    fun markCode(start: Int, end: Int) {
        val mask = code ?: BooleanArray(length).also { code = it }
        for (i in start.coerceAtLeast(0) until end.coerceAtMost(length)) mask[i] = true
    }
    spanStyles.forEach { if (isCode(it.item)) markCode(it.start, it.end) }
    if (codeAnnotationTag != null) getStringAnnotations(codeAnnotationTag, 0, length).forEach { markCode(it.start, it.end) }
    val mask = code
    val spans = raftAutospaceSpans(text, centered, mask?.let { m -> { offset: Int -> m[offset] } })
    if (spans.isEmpty()) return this
    val builder = AnnotatedString.Builder(this)
    spans.forEach { span ->
        builder.addStyle(SpanStyle(letterSpacing = (baseLetterSpacingEm + span.extraEm).em), span.start, span.end)
    }
    return builder.toAnnotatedString()
}

/** [text] with its CJK/Latin gaps as spans, or null when it has none (draw the plain string). */
fun raftAutospacedOrNull(text: String, baseLetterSpacingEm: Float = 0f): AnnotatedString? =
    raftAutospacedOrNull(text, baseLetterSpacingEm, raftLetterSpacingIsCentered)

internal fun raftAutospacedOrNull(text: String, baseLetterSpacingEm: Float, centered: Boolean): AnnotatedString? {
    val spans = raftAutospaceSpans(text, centered)
    if (spans.isEmpty()) return null
    return AnnotatedString(
        text,
        spanStyles = spans.map { AnnotatedString.Range(SpanStyle(letterSpacing = (baseLetterSpacingEm + it.extraEm).em), it.start, it.end) },
    )
}

/**
 * [text] as it is drawn with [style] where [LocalRaftTextAutospace] is on: the gaps added once per
 * text and style ([remember]), so recomposition and scrolling back to a row do not scan it again
 * while it stays composed. [text] itself where auto spacing is off, the style is code, or the text
 * has no boundary. Text that is measured apart from where it is drawn (a `TextMeasurer`) must be
 * measured in this form too.
 */
@Composable
fun rememberRaftAutospaced(text: AnnotatedString, style: TextStyle, codeAnnotationTag: String? = null): AnnotatedString {
    val autospace = LocalRaftTextAutospace.current ?: return text
    if (autospace.isCode(style.toSpanStyle())) return text
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base, autospace, codeAnnotationTag) {
        text.withRaftAutospace(base, autospace.isCode, codeAnnotationTag)
    }
}

/** [rememberRaftAutospaced] for a plain string: null where nothing changes (draw [text] as it is). */
@Composable
fun rememberRaftAutospacedOrNull(text: String, style: TextStyle): AnnotatedString? {
    val autospace = LocalRaftTextAutospace.current ?: return null
    if (autospace.isCode(style.toSpanStyle())) return null
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base) { raftAutospacedOrNull(text, base) }
}
