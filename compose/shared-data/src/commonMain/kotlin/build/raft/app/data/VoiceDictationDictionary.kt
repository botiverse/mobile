package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

// Personal voice dictation dictionary: term validation and the conservative post-send edit-diff
// candidate extractor (#wg-live:#47). A port of botiverse/slock
// `packages/shared/src/voiceDictationDictionary.ts` at staging
// d89185873f2fe8797bbd6c53f252d1fb2e1da82b (#17788); the shared cross-platform vectors
// (`testVectors/voiceDictationDictionaryDiff.vectors.json`) run against it in
// `VoiceDictationDictionaryVectorTest`.
//
// JS regex semantics are reproduced by hand rather than through `Regex` Unicode classes, so the
// Android (ICU), JVM and Kotlin/Native engines cannot disagree: `\s` is JavaScript's whitespace set
// ([isJsWhitespace]), `\p{L}` / `\p{N}` / `\p{Nd}` / `\p{Cc}` / `\p{Cf}` read code point categories,
// and `\d` / `\b` are ASCII as in JS.

/** The slock commit this port and its vendored vectors were taken from. */
@RaftCoreInternalApi
const val VOICE_DICTATION_DICTIONARY_SLOCK_SHA: String = "d89185873f2fe8797bbd6c53f252d1fb2e1da82b"

/** Fixed Raft product glossary sent on every dictation permit (slock `VOICE_DICTATION_FIXED_GLOSSARY`). */
@RaftCoreInternalApi
val VOICE_DICTATION_FIXED_GLOSSARY: List<String> =
    listOf(
        "Raft", "Server", "Computer", "Agent", "Worker", "Artifact", "joint channel", "外部频道", "联合频道",
        "thread", "Action Card", "Labs", "Vault", "Stamp", "Canary", "Raft App", "Claude Code", "Codex",
        "OpenCode", "Antigravity", "Cursor", "Grok", "Kimi", "feature flag", "MCP",
    )

/** Fallback per-term code point cap; the app validates with the server's `limits` once loaded. */
@RaftCoreInternalApi
const val VOICE_DICTATION_DICTIONARY_DEFAULT_MAX_TERM_CODE_POINTS: Int = 60

/** Maximum whitespace-separated words in a stored term (slock `VOICE_DICTATION_DICTIONARY_MAX_WORDS`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DICTIONARY_MAX_WORDS: Int = 6

/** Closed `400 invalid_term` `details.reason` set (slock `VOICE_DICTATION_DICTIONARY_INVALID_TERM_REASONS`). */
@RaftCoreInternalApi
enum class VoiceDictationDictionaryInvalidReason(val wire: String) {
    Empty("empty"),
    TooLong("too_long"),
    ControlChars("control_chars"),
    ForbiddenChars("forbidden_chars"),
    TooManyWords("too_many_words"),
    NotUseful("not_useful"),
    ;

    companion object {
        fun fromWire(value: String?): VoiceDictationDictionaryInvalidReason? = entries.firstOrNull { it.wire == value }
    }
}

@RaftCoreInternalApi
sealed interface VoiceDictationDictionaryTermValidation {
    data class Valid(val term: String, val normalizedTerm: String) : VoiceDictationDictionaryTermValidation

    data class Invalid(val reason: VoiceDictationDictionaryInvalidReason) : VoiceDictationDictionaryTermValidation
}

/** One candidate term from [extractVoiceDictationDictionaryCandidates]. */
@RaftCoreInternalApi
data class VoiceDictationDictionaryCandidate(
    /** The user's casing (NFC, trimmed). */
    val term: String,
    /** Case-insensitive dedup key ([normalizeVoiceDictationDictionaryKey]). */
    val normalizedTerm: String,
)

// ---------------------------------------------------------------------------
// Character classes (JS semantics)
// ---------------------------------------------------------------------------

/** JavaScript `\s`: WhiteSpace + LineTerminator. */
internal fun isJsWhitespace(ch: Char): Boolean =
    when (ch) {
        '\t', '\n', '\u000B', '\u000C', '\r', ' ', ' ', ' ', ' ', ' ', ' ', ' ',
        '　', '﻿',
        -> true
        else -> ch in ' '..' '
    }

/** JS `\s` for a regex character class body (the same set as [isJsWhitespace]). */
private const val JS_WS_CLASS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

private fun codePointAt(text: String, index: Int): Int {
    val ch = text[index]
    if (ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
        return 0x10000 + ((ch.code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00)
    }
    return ch.code
}

private fun charCount(codePoint: Int): Int = if (codePoint > 0xFFFF) 2 else 1

/** `\p{L}`. BMP from the platform's categories; supplementary planes by block. */
private fun isLetterCodePoint(cp: Int): Boolean {
    if (cp <= 0xFFFF) {
        val ch = cp.toChar()
        return !ch.isSurrogate() && ch.isLetter()
    }
    return when (cp) {
        in 0x20000..0x323AF -> true // CJK Unified Ideographs Extensions B–H, Compatibility Supplement
        in 0x1D400..0x1D7CB -> true // Mathematical Alphanumeric letters
        in 0x10000..0x1CFFF -> true // historic & minority scripts (letters dominate)
        in 0x1E000..0x1EFFF -> true
        else -> false
    }
}

/** `\p{Nd}`. */
private fun isDecimalDigitCodePoint(cp: Int): Boolean {
    if (cp <= 0xFFFF) {
        val ch = cp.toChar()
        return !ch.isSurrogate() && ch.category == CharCategory.DECIMAL_DIGIT_NUMBER
    }
    return cp in 0x1D7CE..0x1D7FF || cp in 0x1FBF0..0x1FBF9
}

/** `\p{N}`. */
private fun isNumberCodePoint(cp: Int): Boolean {
    if (cp <= 0xFFFF) {
        val ch = cp.toChar()
        if (ch.isSurrogate()) return false
        return when (ch.category) {
            CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER -> true
            else -> false
        }
    }
    return isDecimalDigitCodePoint(cp)
}

private fun isLetterOrNumberCodePoint(cp: Int): Boolean = isLetterCodePoint(cp) || isNumberCodePoint(cp)

/** `[\p{Cc}\p{Cf}  ]`. */
private fun isControlOrFormatCodePoint(cp: Int): Boolean {
    if (cp <= 0x1F || cp in 0x7F..0x9F || cp == 0x2028 || cp == 0x2029) return true
    if (cp <= 0xFFFF) {
        val ch = cp.toChar()
        return !ch.isSurrogate() && ch.category == CharCategory.FORMAT
    }
    return cp == 0x110BD || cp == 0x110CD || cp in 0x13430..0x1343F || cp in 0x1BCA0..0x1BCA3 ||
        cp in 0x1D173..0x1D17A || cp == 0xE0001 || cp in 0xE0020..0xE007F
}

private inline fun String.anyCodePoint(predicate: (Int) -> Boolean): Boolean {
    var i = 0
    while (i < length) {
        val cp = codePointAt(this, i)
        if (predicate(cp)) return true
        i += charCount(cp)
    }
    return false
}

private fun hasLetterOrNumber(text: String): Boolean = text.anyCodePoint(::isLetterOrNumberCodePoint)

private fun hasLetter(text: String): Boolean = text.anyCodePoint(::isLetterCodePoint)

// ---------------------------------------------------------------------------
// String helpers (JS semantics)
// ---------------------------------------------------------------------------

/** JS `String.prototype.trim`. */
internal fun jsTrim(text: String): String {
    var start = 0
    var end = text.length
    while (start < end && isJsWhitespace(text[start])) start += 1
    while (end > start && isJsWhitespace(text[end - 1])) end -= 1
    return text.substring(start, end)
}

/** JS `text.replace(/\s+/g, " ")`. */
private fun collapseJsWhitespace(text: String): String {
    val out = StringBuilder(text.length)
    var inRun = false
    for (ch in text) {
        if (isJsWhitespace(ch)) {
            if (!inRun) out.append(' ')
            inRun = true
        } else {
            out.append(ch)
            inRun = false
        }
    }
    return out.toString()
}

private fun hasJsWhitespace(text: String): Boolean = text.any(::isJsWhitespace)

/** `Array.from(text).length`: a lone surrogate counts as one. */
@RaftCoreInternalApi
fun countVoiceDictationCodePoints(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        i += if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        count += 1
    }
    return count
}

private fun hasLoneSurrogate(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch.isHighSurrogate()) {
            if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            return true
        }
        if (ch.isLowSurrogate()) return true
        i += 1
    }
    return false
}

private fun stripLoneSurrogates(text: String): String {
    if (!hasLoneSurrogate(text)) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch.isHighSurrogate()) {
            if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                out.append(ch).append(text[i + 1])
                i += 2
            } else {
                i += 1
            }
            continue
        }
        if (!ch.isLowSurrogate()) out.append(ch)
        i += 1
    }
    return out.toString()
}

/** Platform Unicode NFC (`java.text.Normalizer` on JVM, `NSString` on iOS). */
internal expect fun normalizeUnicodeNfc(text: String): String

/** Cross-module Unicode NFC normalization for mention namesake matching (`slock#19931`). */
@RaftCoreInternalApi
fun normalizeRaftUnicodeNfc(text: String): String = normalizeUnicodeNfc(text)

private fun isSingleAsciiCodePoint(text: String, codePoints: Int): Boolean = codePoints == 1 && text.length == 1 && text[0].code <= 0x7F

/**
 * Canonical case-insensitive dedup key: NFC + collapsed whitespace + trimmed + lowercased
 * (slock `normalizeVoiceDictationDictionaryKey`).
 */
@RaftCoreInternalApi
fun normalizeVoiceDictationDictionaryKey(raw: String): String =
    jsTrim(collapseJsWhitespace(normalizeUnicodeNfc(raw))).lowercase()

/**
 * Validates and normalizes a personal dictionary term exactly as the server does on `POST`
 * (slock `validateVoiceDictationDictionaryTerm`). [maxTermCodePoints] is the server's
 * `limits.maxTermCodePoints`, counted in Unicode code points.
 */
@RaftCoreInternalApi
fun validateVoiceDictationDictionaryTerm(
    raw: String,
    maxTermCodePoints: Int = VOICE_DICTATION_DICTIONARY_DEFAULT_MAX_TERM_CODE_POINTS,
): VoiceDictationDictionaryTermValidation {
    if (raw.isEmpty()) return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.Empty)
    if (hasLoneSurrogate(raw) || raw.anyCodePoint(::isControlOrFormatCodePoint)) {
        return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.ControlChars)
    }
    val collapsed = jsTrim(collapseJsWhitespace(normalizeUnicodeNfc(raw)))
    if (collapsed.isEmpty()) return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.Empty)
    if (collapsed.any { it == '<' || it == '>' || it == '`' || it == ',' }) {
        return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.ForbiddenChars)
    }
    val termCodePoints = countVoiceDictationCodePoints(collapsed)
    val normalizedTerm = collapsed.lowercase()
    if (termCodePoints > maxTermCodePoints || countVoiceDictationCodePoints(normalizedTerm) > maxTermCodePoints) {
        return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.TooLong)
    }
    if (collapsed.split(' ').size > VOICE_DICTATION_DICTIONARY_MAX_WORDS) {
        return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.TooManyWords)
    }
    if (isSingleAsciiCodePoint(collapsed, termCodePoints) || !hasLetterOrNumber(collapsed)) {
        return VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.NotUseful)
    }
    return VoiceDictationDictionaryTermValidation.Valid(term = collapsed, normalizedTerm = normalizedTerm)
}

// ---------------------------------------------------------------------------
// Post-send edit-diff candidate extractor
// ---------------------------------------------------------------------------

private object DiffConfig {
    const val MAX_MESSAGE_CODE_POINTS = 2_000
    const val MAX_EDIT_RATIO = 0.35
    const val MAX_HUNKS = 3
    const val MIN_CANDIDATE_CODE_POINTS = 2
    const val MAX_CANDIDATE_CODE_POINTS = 32
    const val MAX_DELETED_CODE_POINTS = 32
    const val MAX_CANDIDATE_WORDS = 3
    const val MIN_PURE_CJK_CODE_POINTS = 2
    const val MAX_PURE_CJK_CODE_POINTS = 8
    const val MAX_DIGITS_IN_CANDIDATE = 3
    const val MAX_DIGIT_RATIO_EXCLUSIVE = 0.4
    const val MIN_HEX_SECRET_LENGTH = 8
    const val MIN_HIGH_ENTROPY_TOKEN_LENGTH = 16
    const val MAX_DIFF_MATRIX_CELLS = 250_000
}

/**
 * slock `computeVoiceDictationEditRatio`: Levenshtein over code points of the trimmed texts,
 * rounded half-up to 4 decimals (JS `Math.round`).
 */
private fun voiceDictationEditRatio(dictated: String, sent: String): Double {
    val metrics = computeDictationEditMetrics(dictated, sent)
    if (metrics.dictatedChars == 0 && metrics.sentChars == 0) return 0.0
    if (metrics.dictatedChars == 0 || metrics.sentChars == 0) return 1.0
    if (metrics.editDistance == 0) return 0.0
    val denom = maxOf(metrics.dictatedChars, metrics.sentChars, 1)
    val rounded = kotlin.math.floor((metrics.editDistance.toDouble() / denom.toDouble()) * 10_000.0 + 0.5) / 10_000.0
    return minOf(1.0, rounded)
}

private enum class DiffTokenKind { Code, Skip, Cjk, Word, Punct }

private class DiffToken(val text: String, val start: Int, val end: Int, val kind: DiffTokenKind)

private fun isCjkCodePoint(cp: Int): Boolean =
    cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xF900..0xFAFF || cp in 0x3040..0x30FF || cp in 0xAC00..0xD7AF

private fun isPureCjk(text: String): Boolean {
    if (text.isEmpty()) return false
    var i = 0
    while (i < text.length) {
        val cp = codePointAt(text, i)
        if (!isCjkCodePoint(cp)) return false
        i += charCount(cp)
    }
    return true
}

private fun isNonCjkLetterOrDigit(cp: Int): Boolean = !isCjkCodePoint(cp) && isLetterOrNumberCodePoint(cp)

private fun isBoundaryBeforeTag(text: String, index: Int): Boolean {
    if (index == 0) return true
    val prev = text[index - 1]
    return isJsWhitespace(prev) || prev in "([{（【「『\"'"
}

private val MARKDOWN_LINK_RE = Regex("""\[[^\]\r\n]+\]\([^)$JS_WS_CLASS\r\n]+\)""")
private val URL_RE = Regex("""(?:https?://|www\.)[^$JS_WS_CLASS<>()\[\]{}"'，。！？；：]+""", RegexOption.IGNORE_CASE)
private val EMAIL_RE = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
private val UNIX_PATH_RE = Regex("""(?:~/|\.{1,2}/|/)[A-Za-z0-9._/@~+-]+""")
private val WIN_PATH_RE = Regex("""[A-Za-z]:\\[^$JS_WS_CLASS]+""")
private val REL_PATH_RE = Regex("""[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)+""")
private const val DOMAIN_TLDS = "com|org|net|io|dev|ai|app|build|cn|co|gov|edu|me|tv|gg|xyz|cloud|site|info|local|internal|test|invalid"
private val DOMAIN_RE =
    Regex(
        """[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\.(?:$DOMAIN_TLDS)""" +
            """(?=\z|[$JS_WS_CLASS,.;:!?()\[\]{}"'，。；：！？])""",
        RegexOption.IGNORE_CASE,
    )

@OptIn(ExperimentalStdlibApi::class)
private fun matchSticky(re: Regex, text: String, pos: Int): String? = re.matchAt(text, pos)?.value

/** `[@#][\p{L}\p{N}_./:-]+` at [pos]. */
private fun matchMentionOrChannel(text: String, pos: Int): String? {
    var i = pos + 1
    while (i < text.length) {
        val cp = codePointAt(text, i)
        val accepted = isLetterOrNumberCodePoint(cp) || (cp < 0x80 && cp.toChar() in "_./:-")
        if (!accepted) break
        i += charCount(cp)
    }
    return if (i > pos + 1) text.substring(pos, i) else null
}

/** slock `tokenizeForDiff`. */
private fun tokenizeForDiff(text: String): List<DiffToken> {
    val tokens = ArrayList<DiffToken>()
    val len = text.length
    var i = 0
    while (i < len) {
        val ch = text[i]
        if (isJsWhitespace(ch)) {
            i += 1
            continue
        }

        // 1. Fenced code block
        if (text.startsWith("```", i)) {
            val closeIdx = text.indexOf("```", i + 3)
            val end = if (closeIdx == -1) len else closeIdx + 3
            tokens += DiffToken(text.substring(i, end), i, end, DiffTokenKind.Code)
            i = end
            continue
        }

        // 2. Inline code / multi-backtick code spans
        if (ch == '`') {
            var tickCount = 1
            while (i + tickCount < len && text[i + tickCount] == '`') tickCount += 1
            val closer = "`".repeat(tickCount)
            var searchFrom = i + tickCount
            var matchedEnd = -1
            while (searchFrom < len) {
                val candidateIdx = text.indexOf(closer, searchFrom)
                if (candidateIdx == -1) break
                val afterEnd = candidateIdx + tickCount
                val precededByTick = candidateIdx > i + tickCount && text[candidateIdx - 1] == '`'
                val followedByTick = afterEnd < len && text[afterEnd] == '`'
                if (!precededByTick && !followedByTick) {
                    if (!text.substring(i + tickCount, candidateIdx).contains('\n')) matchedEnd = afterEnd
                    break
                }
                searchFrom = afterEnd
            }
            val end = if (matchedEnd != -1) matchedEnd else i + tickCount
            tokens += DiffToken(text.substring(i, end), i, end, DiffTokenKind.Code)
            i = end
            continue
        }

        // 3. Markdown link
        val mdLink = if (ch == '[') matchSticky(MARKDOWN_LINK_RE, text, i) else null
        if (mdLink != null) {
            tokens += DiffToken(mdLink, i, i + mdLink.length, DiffTokenKind.Skip)
            i += mdLink.length
            continue
        }

        // 4. URLs, emails, file paths, domains
        val skipMatch =
            matchSticky(URL_RE, text, i)
                ?: matchSticky(EMAIL_RE, text, i)
                ?: matchSticky(UNIX_PATH_RE, text, i)
                ?: matchSticky(WIN_PATH_RE, text, i)
                ?: matchSticky(REL_PATH_RE, text, i)
                ?: matchSticky(DOMAIN_RE, text, i)
        if (skipMatch != null) {
            tokens += DiffToken(skipMatch, i, i + skipMatch.length, DiffTokenKind.Skip)
            i += skipMatch.length
            continue
        }

        // 5. @mention / #channel at a token boundary
        if ((ch == '@' || ch == '#') && isBoundaryBeforeTag(text, i)) {
            val tag = matchMentionOrChannel(text, i)
            if (tag != null) {
                tokens += DiffToken(tag, i, i + tag.length, DiffTokenKind.Skip)
                i += tag.length
                continue
            }
        }

        // 6. CJK single-character token
        val cp = codePointAt(text, i)
        val step = charCount(cp)
        if (isCjkCodePoint(cp)) {
            tokens += DiffToken(text.substring(i, i + step), i, i + step, DiffTokenKind.Cjk)
            i += step
            continue
        }

        // 7. Non-CJK word / technical identifier
        if (isNonCjkLetterOrDigit(cp)) {
            val start = i
            i += step
            while (i < len) {
                val nextCp = codePointAt(text, i)
                val nextStep = charCount(nextCp)
                if (isNonCjkLetterOrDigit(nextCp)) {
                    i += nextStep
                    continue
                }
                if (nextCp == '+'.code || nextCp == '#'.code) {
                    i += nextStep
                    continue
                }
                if ((nextCp == '-'.code || nextCp == '_'.code || nextCp == '.'.code || nextCp == '\''.code) && i + nextStep < len) {
                    val afterCp = codePointAt(text, i + nextStep)
                    if (isNonCjkLetterOrDigit(afterCp)) {
                        i += nextStep
                        continue
                    }
                }
                break
            }
            tokens += DiffToken(text.substring(start, i), start, i, DiffTokenKind.Word)
            continue
        }

        // 8. Punctuation / symbol
        tokens += DiffToken(text.substring(i, i + step), i, i + step, DiffTokenKind.Punct)
        i += step
    }
    return tokens
}

private class TokenDiffHunk(val deleted: MutableList<DiffToken>, val inserted: MutableList<DiffToken>)

private val CJK_SEPARATORS = setOf("和", "与", "及", "或", "跟", "同")

private sealed class DiffSegment {
    class Equal(val aTokens: MutableList<DiffToken>, val bTokens: MutableList<DiffToken>) : DiffSegment()

    class Hunk(val deleted: MutableList<DiffToken>, val inserted: MutableList<DiffToken>) : DiffSegment()
}

/** slock `diffTokenHunks`; null when the middle is too large to diff. */
private fun diffTokenHunks(a: List<DiffToken>, b: List<DiffToken>): List<TokenDiffHunk>? {
    var prefix = 0
    val minLen = minOf(a.size, b.size)
    while (prefix < minLen && a[prefix].text == b[prefix].text) prefix += 1
    var aEnd = a.size
    var bEnd = b.size
    while (aEnd > prefix && bEnd > prefix && a[aEnd - 1].text == b[bEnd - 1].text) {
        aEnd -= 1
        bEnd -= 1
    }
    val midA = a.subList(prefix, aEnd)
    val midB = b.subList(prefix, bEnd)
    if (midA.isEmpty() && midB.isEmpty()) return emptyList()
    val n = midA.size
    val m = midB.size
    if (n.toLong() * m.toLong() > DiffConfig.MAX_DIFF_MATRIX_CELLS) return null

    val cols = m + 1
    val dp = IntArray((n + 1) * cols)
    for (i in n - 1 downTo 0) {
        val rowOff = i * cols
        val nextRowOff = (i + 1) * cols
        val aText = midA[i].text
        for (j in m - 1 downTo 0) {
            dp[rowOff + j] =
                if (aText == midB[j].text) {
                    dp[nextRowOff + j + 1] + 1
                } else {
                    val down = dp[nextRowOff + j]
                    val right = dp[rowOff + j + 1]
                    if (down >= right) down else right
                }
        }
    }

    val segments = ArrayList<DiffSegment>()
    var i = 0
    var j = 0
    while (i < n || j < m) {
        val last = segments.lastOrNull()
        if (i < n && j < m && midA[i].text == midB[j].text) {
            if (last is DiffSegment.Equal) {
                last.aTokens += midA[i]
                last.bTokens += midB[j]
            } else {
                segments += DiffSegment.Equal(mutableListOf(midA[i]), mutableListOf(midB[j]))
            }
            i += 1
            j += 1
        } else if (i < n && (j == m || dp[(i + 1) * cols + j] >= dp[i * cols + j + 1])) {
            if (last is DiffSegment.Hunk) {
                last.deleted += midA[i]
            } else {
                segments += DiffSegment.Hunk(mutableListOf(midA[i]), mutableListOf())
            }
            i += 1
        } else {
            if (last is DiffSegment.Hunk) {
                last.inserted += midB[j]
            } else {
                segments += DiffSegment.Hunk(mutableListOf(), mutableListOf(midB[j]))
            }
            j += 1
        }
    }

    // Merge adjacent CJK hunks separated only by one shared non-conjunction CJK character.
    val merged = ArrayList<DiffSegment>()
    for (seg in segments) {
        val prev = merged.getOrNull(merged.size - 1)
        val prevPrev = merged.getOrNull(merged.size - 2)
        if (
            seg is DiffSegment.Hunk &&
            prev is DiffSegment.Equal &&
            prevPrev is DiffSegment.Hunk &&
            prev.aTokens.size == 1 &&
            prev.aTokens[0].kind == DiffTokenKind.Cjk &&
            prev.aTokens[0].text !in CJK_SEPARATORS &&
            (prevPrev.inserted.lastOrNull()?.kind == DiffTokenKind.Cjk || prevPrev.deleted.lastOrNull()?.kind == DiffTokenKind.Cjk) &&
            (seg.inserted.firstOrNull()?.kind == DiffTokenKind.Cjk || seg.deleted.firstOrNull()?.kind == DiffTokenKind.Cjk)
        ) {
            merged.removeAt(merged.size - 1)
            prevPrev.deleted += prev.aTokens
            prevPrev.deleted += seg.deleted
            prevPrev.inserted += prev.bTokens
            prevPrev.inserted += seg.inserted
            continue
        }
        merged += seg
    }
    return merged.filterIsInstance<DiffSegment.Hunk>().map { TokenDiffHunk(it.deleted, it.inserted) }
}

private const val EDGE_START_CHARS = "(\"'“‘「『【（[.,;:!?，。；：！？"
private const val EDGE_END_CHARS = ")\"'”’」』】）].,;:!?，。；：！？"

private fun stripEdgePunctuation(text: String): String {
    var start = 0
    var end = text.length
    while (start < end && (isJsWhitespace(text[start]) || text[start] in EDGE_START_CHARS)) start += 1
    while (end > start && (isJsWhitespace(text[end - 1]) || text[end - 1] in EDGE_END_CHARS)) end -= 1
    return text.substring(start, end)
}

private val SECRET_PREFIX_RE =
    Regex(
        "^(?:sk_|sk-|pk_|pk-|rk_|ghp_|gho_|ghu_|ghs_|ghr_|github_pat_|xox[a-z]?[-_]?|akia[0-9a-z]|asia[0-9a-z]|" +
            "bearer(?:[$JS_WS_CLASS]+|\\z)|hv1\\.|hv2\\.|eyj[a-z0-9_-]|glpat-|npm_|pypi-|sap_|slock_at_|raft_share_|" +
            "aiza[0-9a-z_-]|gsk_|xai-|whsec_|hf_|sbp_)",
        RegexOption.IGNORE_CASE,
    )
private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
private const val NOT_WORD_BEFORE = "(?<![A-Za-z0-9_])"
private const val NOT_WORD_AFTER = "(?![A-Za-z0-9_])"
private val IPV4_RE = Regex("$NOT_WORD_BEFORE(?:[0-9]{1,3}\\.){3}[0-9]{1,3}$NOT_WORD_AFTER")
private val IPV6_LIKE_RE =
    Regex("(?:^|[$JS_WS_CLASS\\[])[0-9a-f]{1,4}:[0-9a-f:]{2,}(?:\\z|[$JS_WS_CLASS\\]])", RegexOption.IGNORE_CASE)
private val DATE_RE = Regex("$NOT_WORD_BEFORE[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}$NOT_WORD_AFTER")
private val TIME_RE = Regex("$NOT_WORD_BEFORE[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?$NOT_WORD_AFTER")
private val URL_OR_DOMAIN_CANDIDATE_RE =
    Regex("(?:https?://|${NOT_WORD_BEFORE}www\\.|@|/|\\\\|\\.(?:$DOMAIN_TLDS)\\z)", RegexOption.IGNORE_CASE)

private fun isPureHex(text: String): Boolean =
    text.isNotEmpty() && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

private val ENGLISH_STOPWORDS: Set<String> =
    setOf(
        "a", "about", "actually", "after", "again", "all", "already", "also", "am", "an",
        "and", "any", "are", "as", "at", "back", "basically", "be", "because", "been",
        "before", "being", "between", "both", "but", "by", "can", "change", "check", "come",
        "could", "day", "did", "do", "does", "doing", "done", "down", "even", "fine",
        "first", "for", "from", "get", "give", "go", "going", "good", "got", "great",
        "had", "has", "have", "he", "hello", "her", "here", "hey", "hi", "him",
        "his", "how", "i", "if", "in", "into", "is", "issue", "it", "its",
        "just", "know", "last", "let", "like", "long", "look", "make", "many", "may",
        "maybe", "me", "more", "most", "much", "my", "need", "new", "next", "no",
        "nope", "not", "now", "of", "off", "ok", "okay", "old", "on", "one",
        "only", "or", "other", "our", "out", "over", "please", "probably", "problem", "put",
        "really", "right", "said", "same", "say", "see", "she", "should", "so", "some",
        "sorry", "start", "still", "stop", "such", "sure", "take", "than", "thank", "thanks",
        "that", "the", "their", "them", "then", "there", "these", "they", "thing", "things",
        "think", "this", "those", "through", "time", "to", "today", "tomorrow", "too", "two",
        "up", "update", "us", "use", "very", "want", "was", "way", "we", "well",
        "were", "what", "when", "where", "which", "while", "who", "will", "with", "work",
        "working", "would", "yeah", "yes", "yesterday", "yet", "you", "your",
    )

private val CHINESE_STOPWORDS: Set<String> =
    setOf(
        "我们", "你们", "他们", "她们", "它们", "这个", "那个", "这些", "那些", "这里",
        "那里", "什么", "怎么", "为什么", "可以", "可能", "应该", "需要", "已经", "还是",
        "或者", "而且", "但是", "因为", "所以", "如果", "虽然", "不过", "然后", "接着",
        "另外", "其实", "就是", "不是", "没有", "一个", "一些", "一下", "一点", "一起",
        "一样", "一般", "一直", "非常", "比较", "特别", "稍微", "大概", "肯定", "现在",
        "今天", "明天", "昨天", "刚才", "马上", "之后", "之前", "时候", "方面", "问题",
        "情况", "东西", "事情", "觉得", "认为", "希望", "知道", "看到", "收到", "好的",
        "谢谢", "麻烦", "不好意思", "请问", "大家", "同学", "老师", "可以的", "没问题", "是的",
        "好的呢", "一下吧", "不要", "不能", "不会", "不用", "继续", "开始", "结束", "完成",
    )

private fun isHighEntropySecretToken(token: String): Boolean {
    if (hasJsWhitespace(token)) return false
    if (token.length < DiffConfig.MIN_HIGH_ENTROPY_TOKEN_LENGTH) return false
    val symbols = "_.+=-"
    if (!token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in symbols }) return false
    val hasLower = token.any { it in 'a'..'z' }
    val hasUpper = token.any { it in 'A'..'Z' }
    val hasDigit = token.any { it in '0'..'9' }
    val hasSymbol = token.any { it in symbols }
    val classes = listOf(hasLower, hasUpper, hasDigit, hasSymbol).count { it }
    if (classes >= 3 && hasDigit) return true
    if (hasLower && hasUpper && hasSymbol && token.length >= 20) return true
    return false
}

private fun isStopwordCandidate(candidate: String): Boolean {
    val lower = candidate.lowercase()
    if (candidate in CHINESE_STOPWORDS) return true
    if (lower in ENGLISH_STOPWORDS) return true
    val words = lower.split(' ')
    return words.size > 1 && words.all { it in ENGLISH_STOPWORDS || it in CHINESE_STOPWORDS }
}

private fun isAtSentenceStart(text: String, startIndex: Int): Boolean {
    var i = startIndex - 1
    while (i >= 0 && isJsWhitespace(text[i])) i -= 1
    if (i < 0) return true
    return text[i] in ".!?。！？\n"
}

private fun isSensitiveToken(token: String): Boolean {
    if (token.startsWith("#") || token.startsWith("@")) return true
    if (URL_OR_DOMAIN_CANDIDATE_RE.containsMatchIn(token)) return true
    if (SECRET_PREFIX_RE.containsMatchIn(token)) return true
    if (UUID_RE.matches(token)) return true
    val compactHex = token.replace("-", "").replace("_", "")
    if (compactHex.length >= DiffConfig.MIN_HEX_SECRET_LENGTH && isPureHex(compactHex)) return true
    return isHighEntropySecretToken(token)
}

private fun isSensitiveOrNoisyCandidate(candidate: String): Boolean {
    if (!hasLetter(candidate)) return true
    if (IPV4_RE.containsMatchIn(candidate) || IPV6_LIKE_RE.containsMatchIn(candidate)) return true
    if (DATE_RE.containsMatchIn(candidate) || TIME_RE.containsMatchIn(candidate)) return true
    if (isSensitiveToken(candidate)) return true
    for (part in candidate.split(' ')) {
        if (part.isNotEmpty() && isSensitiveToken(part)) return true
    }
    var digitCount = 0
    var nonSpaceCp = 0
    var i = 0
    while (i < candidate.length) {
        val cp = codePointAt(candidate, i)
        i += charCount(cp)
        if (cp <= 0xFFFF && isJsWhitespace(cp.toChar())) continue
        nonSpaceCp += 1
        if (isDecimalDigitCodePoint(cp)) digitCount += 1
    }
    if (
        digitCount > DiffConfig.MAX_DIGITS_IN_CANDIDATE ||
        (nonSpaceCp > 0 && digitCount.toDouble() / nonSpaceCp.toDouble() >= DiffConfig.MAX_DIGIT_RATIO_EXCLUSIVE)
    ) {
        return true
    }
    return isStopwordCandidate(candidate)
}

private fun isTitleCaseAsciiWord(term: String): Boolean =
    term.length >= 2 && term[0] in 'A'..'Z' && term.substring(1).all { it in 'a'..'z' }

/**
 * Conservatively extracts candidate personal dictionary terms from one sent message by diffing
 * [dictatedText] (the composer right after dictation ended) against [sentText] (what was sent).
 * slock `extractVoiceDictationDictionaryCandidates`; pure and deterministic. Neither text leaves
 * the device.
 */
@RaftCoreInternalApi
fun extractVoiceDictationDictionaryCandidates(
    dictatedText: String,
    sentText: String,
    existingTerms: Collection<String> = emptyList(),
    fixedGlossary: Collection<String> = VOICE_DICTATION_FIXED_GLOSSARY,
): List<VoiceDictationDictionaryCandidate> {
    if (dictatedText.length > DiffConfig.MAX_MESSAGE_CODE_POINTS * 4 || sentText.length > DiffConfig.MAX_MESSAGE_CODE_POINTS * 4) {
        return emptyList()
    }
    val dictated = jsTrim(normalizeUnicodeNfc(stripLoneSurrogates(dictatedText)))
    val sent = jsTrim(normalizeUnicodeNfc(stripLoneSurrogates(sentText)))
    if (dictated.isEmpty() || sent.isEmpty() || dictated == sent) return emptyList()
    if (countVoiceDictationCodePoints(dictated) > DiffConfig.MAX_MESSAGE_CODE_POINTS || countVoiceDictationCodePoints(sent) > DiffConfig.MAX_MESSAGE_CODE_POINTS) {
        return emptyList()
    }
    if (voiceDictationEditRatio(dictated, sent) > DiffConfig.MAX_EDIT_RATIO) return emptyList()

    val hunks = diffTokenHunks(tokenizeForDiff(dictated), tokenizeForDiff(sent)) ?: return emptyList()
    if (hunks.isEmpty() || hunks.size > DiffConfig.MAX_HUNKS) return emptyList()

    val known = HashSet<String>()
    for (term in fixedGlossary) normalizeVoiceDictationDictionaryKey(term).takeIf { it.isNotEmpty() }?.let(known::add)
    for (term in existingTerms) normalizeVoiceDictationDictionaryKey(term).takeIf { it.isNotEmpty() }?.let(known::add)

    val emitted = HashSet<String>()
    val results = ArrayList<VoiceDictationDictionaryCandidate>()
    for (hunk in hunks) {
        // Local non-empty -> non-empty replacements only.
        if (hunk.deleted.isEmpty() || hunk.inserted.isEmpty()) continue
        if (hunk.deleted.any { it.kind == DiffTokenKind.Code || it.kind == DiffTokenKind.Skip }) continue
        if (hunk.inserted.any { it.kind == DiffTokenKind.Code || it.kind == DiffTokenKind.Skip }) continue

        val firstIns = hunk.inserted.first()
        val lastIns = hunk.inserted.last()
        val firstDel = hunk.deleted.first()
        val lastDel = hunk.deleted.last()

        val rawDeleted = jsTrim(collapseJsWhitespace(stripEdgePunctuation(dictated.substring(firstDel.start, lastDel.end))))
        if (rawDeleted.isEmpty() || countVoiceDictationCodePoints(rawDeleted) > DiffConfig.MAX_DELETED_CODE_POINTS) continue

        val rawInserted = stripEdgePunctuation(sent.substring(firstIns.start, lastIns.end))
        val validated = validateVoiceDictationDictionaryTerm(rawInserted) as? VoiceDictationDictionaryTermValidation.Valid ?: continue
        val term = validated.term
        val normalizedTerm = validated.normalizedTerm
        val cp = countVoiceDictationCodePoints(term)
        if (cp < DiffConfig.MIN_CANDIDATE_CODE_POINTS || cp > DiffConfig.MAX_CANDIDATE_CODE_POINTS) continue
        if (term.split(' ').size > DiffConfig.MAX_CANDIDATE_WORDS) continue
        if (isPureCjk(term) && (cp < DiffConfig.MIN_PURE_CJK_CODE_POINTS || cp > DiffConfig.MAX_PURE_CJK_CODE_POINTS)) continue

        // Skip trivial sentence-initial Title-Case capitalization ("hello" -> "Hello").
        if (
            normalizeVoiceDictationDictionaryKey(rawDeleted) == normalizedTerm &&
            isTitleCaseAsciiWord(term) &&
            isAtSentenceStart(sent, firstIns.start)
        ) {
            continue
        }

        if (isSensitiveOrNoisyCandidate(term)) continue
        val words = normalizedTerm.split(' ')
        val allWordsKnown =
            words.size > 1 && words.all { it in known || it in ENGLISH_STOPWORDS || it in CHINESE_STOPWORDS }
        if (normalizedTerm in known || allWordsKnown || normalizedTerm in emitted) continue

        emitted += normalizedTerm
        results += VoiceDictationDictionaryCandidate(term = term, normalizedTerm = normalizedTerm)
    }
    return results
}
