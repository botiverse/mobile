package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Plain-text formatting and caption placement for sticker messages (`#proj-mobile:#702`, port of
 * `botiverse/slock` `packages/shared/src/stickerText.ts` at `f25afd0793`).
 *
 * The sender's own words always come first, then the sticker's meaning, so a 👍 sticker under
 * "don't send yet" is never read as agreement:
 *
 *   en     Don't send yet · [Sticker] 👍 Otter giving a thumbs-up
 *   zh-cn  先别发 · [贴纸] 👍 水獭点赞
 *
 * Verified against the shared `stickerText.v1.vector.json` across all 8 display locales.
 */
@RaftCoreInternalApi val STICKER_TEXT_WORD: Map<String, String> =
    mapOf(
        "en" to "Sticker",
        "es" to "Pegatina",
        "pt-br" to "Figurinha",
        "ru" to "Стикер",
        "ko" to "스티커",
        "ja" to "スタンプ",
        "zh-cn" to "贴纸",
        "zh-tw" to "貼圖",
    )

/** Between the sender's words and the sticker. */
@RaftCoreInternalApi const val STICKER_TEXT_SEPARATOR: String = " · "

/** Longest caption drawn on the sticker, in user-perceived characters (UAX #29 grapheme clusters). */
@RaftCoreInternalApi const val STICKER_OVERLAY_MAX_GRAPHEMES: Int = 8

@RaftCoreInternalApi data class StickerTextInput(
    /** The message content as stored. The attachments-only placeholder counts as no words. */
    val body: String? = null,
    /** The message's sticker reference, if it has one. */
    val sticker: StickerRef? = null,
    /** The message shows an attachment as a sticker but carries no reference (sent before packs). */
    val legacySticker: Boolean = false,
)

@RaftCoreInternalApi enum class StickerCaptionPlacement(val wireValue: String) {
    Overlay("overlay"),
    Below("below"),
}

private fun normalizeStickerLocale(locale: String): String =
    locale.trim().lowercase().replace('_', '-')

// JavaScript String.prototype.trim() removes Unicode whitespace + BOM.
private fun String.trimJsWhitespace(): String =
    trim { ch ->
        ch.isWhitespace() ||
            ch == '\u00A0' ||
            ch == '\u1680' ||
            ch in '\u2000'..'\u200A' ||
            ch == '\u2028' ||
            ch == '\u2029' ||
            ch == '\u202F' ||
            ch == '\u205F' ||
            ch == '\u3000' ||
            ch == '\uFEFF'
    }

/**
 * Plain text for a message that may carry a sticker. Without a sticker (no reference, not legacy)
 * it is the body, trimmed. Newlines in the body are kept as written; callers that need one line
 * collapse whitespace themselves, matching `botiverse/slock`.
 */
@RaftCoreInternalApi fun formatStickerText(input: StickerTextInput, locale: String): String {
    val hasSticker = input.sticker != null || input.legacySticker
    val body = messageTextBesideAttachments(input.body.orEmpty(), if (hasSticker) 1 else 0).trimJsWhitespace()
    if (!hasSticker) return body
    val normalizedLocale = normalizeStickerLocale(locale)
    val word = "[${STICKER_TEXT_WORD[normalizedLocale] ?: STICKER_TEXT_WORD.getValue("en")}]"
    val resolved = input.sticker?.let(::resolveSticker)
    val meaning =
        if (resolved != null) {
            val label = resolved.item.labels[normalizedLocale] ?: resolved.item.labels.getValue("en")
            "$word ${resolved.item.emoji} $label"
        } else {
            word
        }
    return if (body.isNotEmpty()) "$body$STICKER_TEXT_SEPARATOR$meaning" else meaning
}

/**
 * Anything that would render as more than plain text: an @mention, a #channel or task reference,
 * Markdown emphasis, code, links, math, HTML and entities, tables and escapes, a link scheme or
 * a `www.` autolink. Conservative on purpose.
 */
private val StickerRichTextPattern =
    Regex("""[@#*_~`\[\]()<>|\\$&]|://|\bwww\.""", RegexOption.IGNORE_CASE)

/** Block syntax that only counts at the start of the line: list item or thematic break. */
private val StickerBlockStartPattern =
    Regex("""^(?:(?:[-+]|[0-9]+[.)])(?:\s|$)|-(?:\s*-){2,}\s*$)""")

private fun String.containsLineBreak(): Boolean =
    any { ch -> ch == '\r' || ch == '\n' || ch == '\u2028' || ch == '\u2029' }

/**
 * Where a sticker message's words are shown: drawn on the sticker ([StickerCaptionPlacement.Overlay])
 * only when they are one short line of plain text of at most [STICKER_OVERLAY_MAX_GRAPHEMES]
 * grapheme clusters; otherwise [StickerCaptionPlacement.Below].
 */
@RaftCoreInternalApi fun stickerCaptionPlacement(body: String?): StickerCaptionPlacement {
    val text = messageTextBesideAttachments(body.orEmpty(), 1).trimJsWhitespace()
    if (text.isEmpty() || text.containsLineBreak()) return StickerCaptionPlacement.Below
    if (StickerRichTextPattern.containsMatchIn(text) || StickerBlockStartPattern.containsMatchIn(text)) {
        return StickerCaptionPlacement.Below
    }
    return if (countStickerGraphemeClusters(text) <= STICKER_OVERLAY_MAX_GRAPHEMES) {
        StickerCaptionPlacement.Overlay
    } else {
        StickerCaptionPlacement.Below
    }
}

/**
 * Locale-independent UAX #29 Extended Grapheme Cluster counter in pure Kotlin so Android, iOS,
 * Desktop, and JVM 17 unit tests count identical clusters (combining accents, surrogate-pair
 * emoji, ZWJ emoji sequences, skin-tone modifiers, subdivision tags, regional-indicator flags,
 * keycap sequences, and Hangul Jamo).
 */
@RaftCoreInternalApi fun countStickerGraphemeClusters(text: String): Int {
    if (text.isEmpty()) return 0
    val codePoints = text.toCodePointList()
    var count = 0
    var inExtPicChain = false
    var sawZwjAfterExtPic = false
    var consecutiveRi = 0
    var prevKind = GraphemeKind.Other

    for (index in codePoints.indices) {
        val cp = codePoints[index]
        val kind = classifyGraphemeCodePoint(cp)
        val isExtPic = isExtendedPictographic(cp)

        val joinWithPrevious =
            if (index == 0) {
                false
            } else {
                when {
                    // GB3: CR × LF
                    prevKind == GraphemeKind.CR && kind == GraphemeKind.LF -> true
                    // GB4 / GB5: break around Control / CR / LF
                    prevKind == GraphemeKind.Control || prevKind == GraphemeKind.CR || prevKind == GraphemeKind.LF -> false
                    kind == GraphemeKind.Control || kind == GraphemeKind.CR || kind == GraphemeKind.LF -> false
                    // GB6 / GB7 / GB8: Hangul syllable sequences
                    prevKind == GraphemeKind.L &&
                        (kind == GraphemeKind.L || kind == GraphemeKind.V || kind == GraphemeKind.LV || kind == GraphemeKind.LVT) -> true
                    (prevKind == GraphemeKind.LV || prevKind == GraphemeKind.V) &&
                        (kind == GraphemeKind.V || kind == GraphemeKind.T) -> true
                    (prevKind == GraphemeKind.LVT || prevKind == GraphemeKind.T) && kind == GraphemeKind.T -> true
                    // GB9: × (Extend | ZWJ)
                    kind == GraphemeKind.Extend || kind == GraphemeKind.ZWJ -> true
                    // GB9a: × SpacingMark
                    kind == GraphemeKind.SpacingMark -> true
                    // GB9b: Prepend ×
                    prevKind == GraphemeKind.Prepend -> true
                    // GB11: Extended_Pictographic Extend* ZWJ × Extended_Pictographic
                    sawZwjAfterExtPic && isExtPic -> true
                    // GB12 / GB13: pair Regional Indicators
                    kind == GraphemeKind.RegionalIndicator && (consecutiveRi % 2 == 1) -> true
                    else -> false
                }
            }

        if (!joinWithPrevious) {
            count++
            inExtPicChain = isExtPic
            sawZwjAfterExtPic = false
            consecutiveRi = if (kind == GraphemeKind.RegionalIndicator) 1 else 0
        } else {
            when {
                kind == GraphemeKind.RegionalIndicator -> {
                    consecutiveRi++
                    inExtPicChain = false
                    sawZwjAfterExtPic = false
                }
                kind == GraphemeKind.ZWJ -> {
                    sawZwjAfterExtPic = inExtPicChain
                    consecutiveRi = 0
                }
                kind == GraphemeKind.Extend -> {
                    // Extend preserves an active Extended_Pictographic chain, clears ZWJ state.
                    sawZwjAfterExtPic = false
                    consecutiveRi = 0
                }
                sawZwjAfterExtPic && isExtPic -> {
                    inExtPicChain = true
                    sawZwjAfterExtPic = false
                    consecutiveRi = 0
                }
                else -> {
                    inExtPicChain = isExtPic
                    sawZwjAfterExtPic = false
                    consecutiveRi = 0
                }
            }
        }
        prevKind = kind
    }
    return count
}

private enum class GraphemeKind {
    CR,
    LF,
    Control,
    Extend,
    ZWJ,
    RegionalIndicator,
    Prepend,
    SpacingMark,
    L,
    V,
    T,
    LV,
    LVT,
    Other,
}

private fun String.toCodePointList(): IntArray {
    val result = IntArray(length)
    var out = 0
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            val lo = this[i + 1]
            result[out++] = ((c.code - 0xD800) shl 10) + (lo.code - 0xDC00) + 0x10000
            i += 2
        } else {
            result[out++] = c.code
            i += 1
        }
    }
    return if (out == result.size) result else result.copyOf(out)
}

private fun classifyGraphemeCodePoint(cp: Int): GraphemeKind =
    when {
        cp == 0x000D -> GraphemeKind.CR
        cp == 0x000A -> GraphemeKind.LF
        cp == 0x200D -> GraphemeKind.ZWJ
        cp in 0x1F1E6..0x1F1FF -> GraphemeKind.RegionalIndicator
        cp in 0x1F3FB..0x1F3FF -> GraphemeKind.Extend // Emoji skin-tone modifiers
        cp in 0xE0020..0xE007F -> GraphemeKind.Extend // Tag characters (subdivision flags)
        cp in 0xE0100..0xE01EF -> GraphemeKind.Extend // Variation Selectors Supplement
        cp in 0xFE00..0xFE0F -> GraphemeKind.Extend // Variation Selectors
        cp == 0x200C || cp == 0xFF9E || cp == 0xFF9F -> GraphemeKind.Extend
        cp in 0x1100..0x115F || cp in 0xA960..0xA97C -> GraphemeKind.L
        cp in 0x1160..0x11A7 || cp in 0xD7B0..0xD7C6 -> GraphemeKind.V
        cp in 0x11A8..0x11FF || cp in 0xD7CB..0xD7FB -> GraphemeKind.T
        cp in 0xAC00..0xD7A3 -> if ((cp - 0xAC00) % 28 == 0) GraphemeKind.LV else GraphemeKind.LVT
        cp in 0x0600..0x0605 || cp == 0x06DD || cp == 0x070F || cp == 0x0890 || cp == 0x0891 ||
            cp == 0x08E2 || cp == 0x110BD || cp == 0x110CD -> GraphemeKind.Prepend
        cp <= 0xFFFF -> {
            val ch = cp.toChar()
            when (ch.category) {
                CharCategory.NON_SPACING_MARK,
                CharCategory.ENCLOSING_MARK,
                -> GraphemeKind.Extend
                CharCategory.COMBINING_SPACING_MARK -> GraphemeKind.SpacingMark
                CharCategory.CONTROL,
                CharCategory.LINE_SEPARATOR,
                CharCategory.PARAGRAPH_SEPARATOR,
                -> GraphemeKind.Control
                else -> GraphemeKind.Other
            }
        }
        isSupplementaryExtend(cp) -> GraphemeKind.Extend
        else -> GraphemeKind.Other
    }

private fun isSupplementaryExtend(cp: Int): Boolean =
    cp in 0x101FD..0x101FD ||
        cp in 0x102E0..0x102E0 ||
        cp in 0x10376..0x1037A ||
        cp in 0x10A01..0x10A03 ||
        cp in 0x10A05..0x10A06 ||
        cp in 0x10A0C..0x10A0F ||
        cp in 0x10A38..0x10A3A ||
        cp == 0x10A3F ||
        cp in 0x1D165..0x1D169 ||
        cp in 0x1D16D..0x1D172 ||
        cp in 0x1D17B..0x1D182 ||
        cp in 0x1D185..0x1D18B ||
        cp in 0x1D1AA..0x1D1AD ||
        cp in 0x1E000..0x1E02A

private fun isExtendedPictographic(cp: Int): Boolean =
    cp in 0x1F000..0x1FAFF ||
        cp in 0x1FC00..0x1FFFD ||
        cp in 0x2600..0x27BF ||
        cp in 0x231A..0x231B ||
        cp in 0x23E9..0x23FA ||
        cp == 0x203C ||
        cp == 0x2049 ||
        cp == 0x2122 ||
        cp == 0x2139 ||
        cp in 0x2194..0x2199 ||
        cp in 0x21A9..0x21AA ||
        cp == 0x2328 ||
        cp == 0x23CF ||
        cp == 0x24C2 ||
        cp in 0x25AA..0x25AB ||
        cp == 0x25B6 ||
        cp == 0x25C0 ||
        cp in 0x25FB..0x25FE ||
        cp == 0x2934 ||
        cp == 0x2935 ||
        cp in 0x2B05..0x2B07 ||
        cp in 0x2B1B..0x2B1C ||
        cp == 0x2B50 ||
        cp == 0x2B55 ||
        cp == 0x3030 ||
        cp == 0x303D ||
        cp == 0x3297 ||
        cp == 0x3299
