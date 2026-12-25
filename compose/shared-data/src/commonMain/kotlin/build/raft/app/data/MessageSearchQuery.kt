package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

// Ported from botiverse/slock `packages/shared/src/messageSearchQuery.ts` (slock #19960 / #19980).
//
// The words of a message search travel in an address: the request's `q`. The CDN in front of Raft
// refuses an address over 8,192 bytes (HTTP 414), and a Chinese character takes nine of them. So a
// text too long for that, such as a whole message pasted to find it again, is searched by its
// beginning: some hundred words single it out as well as all of them.

/** The longest `q`, in bytes, however an address writes it. The rest of the 8,192 is for the path, the filters and the cursor. */
@RaftCoreInternalApi const val MESSAGE_SEARCH_QUERY_MAX_BYTES: Int = 6_000

/**
 * How many bytes a code point takes in an address, at most: a space is `+` to form-urlencoding and
 * `%20` to percent-encoding, and clients write by either.
 */
private fun messageSearchAddressBytes(codePoint: Int): Int =
    when {
        (codePoint in 'A'.code..'Z'.code) ||
            (codePoint in 'a'.code..'z'.code) ||
            (codePoint in '0'.code..'9'.code) ||
            codePoint == '.'.code ||
            codePoint == '_'.code ||
            codePoint == '-'.code -> 1
        codePoint < 0x80 -> 3
        codePoint < 0x800 -> 6
        codePoint < 0x10000 -> 9
        else -> 12
    }

/** Unicode `\p{Script=Han}` ranges (CJK unified, compatibility, radicals, ideographic marks). */
private fun isHanCodePoint(cp: Int): Boolean =
    cp in 0x4E00..0x9FFF ||
        cp in 0x3400..0x4DBF ||
        cp in 0x20000..0x2A6DF ||
        cp in 0x2A700..0x2B81D ||
        cp in 0x2B820..0x2CEAD ||
        cp in 0x2CEB0..0x2EBE0 ||
        cp in 0x2EBF0..0x2EE5D ||
        cp in 0x30000..0x3134A ||
        cp in 0x31350..0x33479 ||
        cp in 0xF900..0xFA6D ||
        cp in 0xFA70..0xFAD9 ||
        cp in 0x2F800..0x2FA1D ||
        cp in 0x2E80..0x2E99 ||
        cp in 0x2E9B..0x2EF3 ||
        cp in 0x2F00..0x2FD5 ||
        cp == 0x3005 ||
        cp == 0x3007 ||
        cp in 0x3021..0x3029 ||
        cp in 0x3038..0x303B ||
        cp in 0x16FE2..0x16FE3 ||
        cp in 0x16FF0..0x16FF6

/** ECMAScript `\s` whitespace code points. */
internal fun isSearchWhitespaceCodePoint(cp: Int): Boolean =
    cp in 0x0009..0x000D ||
        cp == 0x0020 ||
        cp == 0x00A0 ||
        cp == 0x1680 ||
        cp in 0x2000..0x200A ||
        cp == 0x2028 ||
        cp == 0x2029 ||
        cp == 0x202F ||
        cp == 0x205F ||
        cp == 0x3000 ||
        cp == 0xFEFF

/** Trims leading and trailing ECMAScript `\s` whitespace (including U+FEFF BOM and U+00A0 NBSP). */
private fun String.trimSearchWhitespace(): String = trim { isSearchWhitespaceCodePoint(it.code) }

/** ECMAScript `(?!\p{Script=Han})[\p{L}\p{M}\p{N}_]`. */
private fun isNonHanWordCodePoint(cp: Int): Boolean {
    if (isHanCodePoint(cp)) return false
    if (cp == '_'.code) return true
    if (cp <= 0xFFFF) {
        return when (cp.toChar().category) {
            CharCategory.UPPERCASE_LETTER,
            CharCategory.LOWERCASE_LETTER,
            CharCategory.TITLECASE_LETTER,
            CharCategory.MODIFIER_LETTER,
            CharCategory.OTHER_LETTER,
            CharCategory.NON_SPACING_MARK,
            CharCategory.COMBINING_SPACING_MARK,
            CharCategory.ENCLOSING_MARK,
            CharCategory.DECIMAL_DIGIT_NUMBER,
            CharCategory.LETTER_NUMBER,
            CharCategory.OTHER_NUMBER -> true
            else -> false
        }
    }
    // Supplementary Plane 1 scripts / math alphanumerics and variation selectors (excluding emoji 0x1F000..0x1FFFF and Han).
    return cp in 0x10000..0x1CFFF ||
        cp in 0x1D400..0x1D7FF ||
        cp in 0x1E000..0x1EFFF ||
        cp in 0xE0100..0xE01EF
}

private fun String.codePointAtIndex(index: Int): Int {
    val first = this[index]
    if (first.isHighSurrogate() && index + 1 < length) {
        val second = this[index + 1]
        if (second.isLowSurrogate()) {
            return 0x10000 + ((first.code - 0xD800) shl 10) + (second.code - 0xDC00)
        }
    }
    return first.code
}

private fun codePointUnitCount(cp: Int): Int = if (cp > 0xFFFF) 2 else 1

/**
 * As many of [text]'s first `WRITTEN_TOGETHER` parts (`\p{Script=Han}+|[^\s\p{Script=Han}]+`) as
 * [MESSAGE_SEARCH_QUERY_MAX_BYTES] holds, counting intervening whitespace bytes.
 */
private fun beginningWrittenTogether(text: String): String {
    var bytes = 0
    var end = 0
    var i = 0
    val len = text.length
    while (i < len) {
        // Consume any whitespace between parts; its bytes count toward the next part.
        var partBytes = 0
        while (i < len) {
            val cp = text.codePointAtIndex(i)
            if (!isSearchWhitespaceCodePoint(cp)) break
            partBytes += messageSearchAddressBytes(cp)
            i += codePointUnitCount(cp)
            if (bytes + partBytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) return text.substring(0, end)
        }
        if (i >= len) break
        val firstCp = text.codePointAtIndex(i)
        val hanRun = isHanCodePoint(firstCp)
        while (i < len) {
            val cp = text.codePointAtIndex(i)
            val matches = if (hanRun) isHanCodePoint(cp) else (!isSearchWhitespaceCodePoint(cp) && !isHanCodePoint(cp))
            if (!matches) break
            partBytes += messageSearchAddressBytes(cp)
            i += codePointUnitCount(cp)
            if (bytes + partBytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) return text.substring(0, end)
        }
        bytes += partBytes
        if (bytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) break
        end = i
    }
    return text.substring(0, end)
}

/**
 * As many of [text]'s first `WORDS` parts (`((?!\p{Script=Han})[\p{L}\p{M}\p{N}_])+|.`) as
 * [MESSAGE_SEARCH_QUERY_MAX_BYTES] holds.
 */
private fun beginningByWords(text: String): String {
    var bytes = 0
    var end = 0
    var i = 0
    val len = text.length
    while (i < len) {
        var partBytes = 0
        val firstCp = text.codePointAtIndex(i)
        if (isNonHanWordCodePoint(firstCp)) {
            while (i < len) {
                val cp = text.codePointAtIndex(i)
                if (!isNonHanWordCodePoint(cp)) break
                partBytes += messageSearchAddressBytes(cp)
                i += codePointUnitCount(cp)
                if (bytes + partBytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) return text.substring(0, end)
            }
        } else {
            partBytes = messageSearchAddressBytes(firstCp)
            i += codePointUnitCount(firstCp)
        }
        bytes += partBytes
        if (bytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) break
        end = i
    }
    return text.substring(0, end)
}

/** As many of [text]'s first Unicode code points as [MESSAGE_SEARCH_QUERY_MAX_BYTES] holds. */
private fun beginningByCharacters(text: String): String {
    var bytes = 0
    var end = 0
    var i = 0
    val len = text.length
    while (i < len) {
        val cp = text.codePointAtIndex(i)
        val cpBytes = messageSearchAddressBytes(cp)
        if (bytes + cpBytes > MESSAGE_SEARCH_QUERY_MAX_BYTES) break
        bytes += cpBytes
        i += codePointUnitCount(cp)
        end = i
    }
    return text.substring(0, end)
}

/**
 * The words a message search for [text] sends (shared `toMessageSearchQuery`, slock #19960/#19980):
 * the text, trimmed, or as much of its beginning as an address holds, without cutting inside a
 * word, URL, path, or Han run unless that would sacrifice more than half the budget. Every client
 * searches by this, so the same text gives the same search, and a search's next page sends the
 * same words as its first.
 */
@RaftCoreInternalApi fun toMessageSearchQuery(text: String): String {
    val query = text.trimSearchWhitespace()
    // No UTF-16 unit takes more than nine bytes (a 2-unit surrogate pair takes 12 <= 18).
    if (query.length * 9 <= MESSAGE_SEARCH_QUERY_MAX_BYTES) return query
    val together = beginningWrittenTogether(query)
    val characters = beginningByCharacters(query)
    if (together.length * 2 > characters.length) return together
    val words = beginningByWords(query)
    if (words.length * 2 > characters.length) return words
    return characters
}

/** Unicode code point count of [text] (matches JS `Array.from(text).length`). */
@RaftCoreInternalApi fun messageSearchCodePointCount(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        i += if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        count += 1
    }
    return count
}

/**
 * Returns the searched code-point count when [query] exceeds one message search address and is not
 * actively being composed by an IME (web `SearchTextCutNote`, slock #19960/#19980), else null.
 */
@RaftCoreInternalApi fun messageSearchCutCharCount(query: String, isComposing: Boolean = false): Int? {
    if (isComposing) return null
    val trimmed = query.trimSearchWhitespace()
    val searched = toMessageSearchQuery(trimmed)
    if (searched == trimmed) return null
    return messageSearchCodePointCount(searched)
}
