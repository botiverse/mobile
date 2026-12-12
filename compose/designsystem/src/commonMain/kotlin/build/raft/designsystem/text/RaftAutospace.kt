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
 * The classes are Chrome's (Blink `TextAutoSpace::Apply`, text_auto_space.cc; the sets are built in
 * character_property_data_generator.cc `SetEastAsianSpacing`, UTR #59): "Wide" is the ideograph
 * side, "Narrow" (letters and decimal digits of any script, not full- or half-width) the other, and
 * "Conditional" narrow punctuation (`, . : ; ! ? % # & @`) is the other side only where the text's
 * language is Chinese (`IsMacrolanguageChinese`): the web's `<html lang>` is the UI language, so
 * [RaftTextAutospace.chinese] follows the App's. `scripts/generate_autospace_tables.py --check`
 * compares this classifier with Chrome's derivation code point by code point.
 *
 * Mobile draws it with a `letterSpacing` span on characters at each boundary, because that is the
 * only per-character advance Compose lets common code add. The two text engines spread that
 * spacing differently (checked in their sources):
 * - Skia's paragraph (iOS, desktop; `Run::addLetterSpacesEvenly`) adds it after the glyph, so
 *   1/8 em on the character before the boundary draws exactly the web's gap.
 * - Android's Minikin (`LayoutCore.cpp`) adds half before and half after every character, so no
 *   single span puts the whole gap on one side. [raftAutospaceSpans] never spaces a letter or
 *   digit that has a Latin neighbour, so the inside of a word or number draws exactly as without
 *   auto spacing; the gap comes from the ideographs' spacing, and what can't land on a boundary
 *   goes where it shows least (see [RaftAutospaceAtoms.centeredSpans]).
 */

/** The gap `text-autospace: normal` draws at each boundary: 1/8 em. */
const val RaftAutospaceGapEm: Float = 0.125f

/**
 * Auto spacing for the text below, or null for none. [isCode] tells code (a monospace span, which
 * keeps `no-autospace` as on the web) from prose. [chinese]: the text's language is Chinese, so
 * narrow punctuation beside an ideograph gets a gap too (UTR #59 "Conditional"), as Chrome draws it
 * under `lang="zh-…"`.
 */
@Immutable
class RaftTextAutospace(
    val isCode: (SpanStyle) -> Boolean = { it.fontFamily == FontFamily.Monospace },
    val chinese: Boolean = false,
)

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

/**
 * Whether the platform drops the half of a character's letter spacing that falls before the
 * start of a line (Android 15+ Minikin; it drops the half after the end of a line too).
 */
internal expect val raftLetterSpacingTrimmedAtLineStart: Boolean

/** Which side of a boundary a character is on; null for everything else (no gap, ends adjacency). */
internal enum class RaftAutospaceClass { Ideograph, Alnum }

/*
 * The ideograph side, as Chrome classes it (UTR #59 East_Asian_Spacing "Wide", which Chrome's
 * TextAutoSpace reads): code points whose Script or Script_Extensions is Han, Hiragana, Katakana,
 * Bopomofo, Hangul, Yi, Tangut, Khitan Small Script or Nushu, less punctuation, symbols (other
 * than modifier symbols), other numbers and half-width forms, plus U+3013 GETA MARK. Derived from Unicode 17.0.0 (Scripts.txt,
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
        0xA000, 0xA48C, // Yi Syllables
        0xA960, 0xA97C, // Hangul Jamo Extended-A
        0xAC00, 0xD7FB, // Hangul Syllables, Hangul Jamo Extended-B
        0xF900, 0xFAD9, // CJK Compatibility Ideographs
        0x16FE0, 0x16FE1, // Tangut and Nushu iteration marks
        0x16FE3, 0x16FE3, // 𖿣 old Chinese iteration mark
        0x16FF2, 0x16FF6, // Han-script additions in Ideographic Symbols and Punctuation
        0x17000, 0x18CD5, // Tangut, Tangut Components
        0x18CFF, 0x18D1E, // Khitan Small Script, Tangut Supplement
        0x18D80, 0x18DF2, // Tangut Components Supplement
        0x1AFF0, 0x1B167, // Kana Extended-B, Kana Supplement, Kana Extended-A, Small Kana Extension
        0x1B170, 0x1B2FB, // Nushu
        0x20000, 0x3FFFD, // planes 2 and 3: CJK Unified Ideographs Extensions B and on, compatibility supplement
    )

/*
 * Letters and digits that are not the Latin side: Chrome's "Narrow" class leaves out full-width and
 * half-width forms. Full-width digits and Latin letters (U+FF10-FF19, U+FF21-FF3A, U+FF41-FF5A, as
 * the web helper), half-width katakana and Hangul.
 */
private val OtherLetterRanges =
    intArrayOf(
        0xFF10, 0xFF19,
        0xFF21, 0xFF3A,
        0xFF41, 0xFF5A,
        0xFF66, 0xFFDC,
    )

/* UTR #59 Conditional: narrow punctuation (gc=Po, not F/H/W, less " ' * / · † ‡ …).
 * Generated by scripts/generate_autospace_tables.py (Unicode 17.0.0). */
private val ConditionalRanges =
    intArrayOf(
        0x21, 0x21, 0x23, 0x23, 0x25, 0x26, 0x2C, 0x2C, 0x2E, 0x2E, 0x3A, 0x3B,
        0x3F, 0x40, 0x5C, 0x5C, 0xA1, 0xA1, 0xA7, 0xA7, 0xB6, 0xB6, 0xBF, 0xBF,
        0x37E, 0x37E, 0x387, 0x387, 0x55A, 0x55F, 0x589, 0x589, 0x5C0, 0x5C0, 0x5C3, 0x5C3,
        0x5C6, 0x5C6, 0x5F3, 0x5F4, 0x609, 0x60A, 0x60C, 0x60D, 0x61B, 0x61B, 0x61D, 0x61F,
        0x66A, 0x66D, 0x6D4, 0x6D4, 0x700, 0x70D, 0x7F7, 0x7F9, 0x830, 0x83E, 0x85E, 0x85E,
        0x964, 0x965, 0x970, 0x970, 0x9FD, 0x9FD, 0xA76, 0xA76, 0xAF0, 0xAF0, 0xC77, 0xC77,
        0xC84, 0xC84, 0xDF4, 0xDF4, 0xE4F, 0xE4F, 0xE5A, 0xE5B, 0xF04, 0xF12, 0xF14, 0xF14,
        0xF85, 0xF85, 0xFD0, 0xFD4, 0xFD9, 0xFDA, 0x104A, 0x104F, 0x10FB, 0x10FB, 0x1360, 0x1368,
        0x166E, 0x166E, 0x16EB, 0x16ED, 0x1735, 0x1736, 0x17D4, 0x17D6, 0x17D8, 0x17DA, 0x1800, 0x1805,
        0x1807, 0x180A, 0x1944, 0x1945, 0x1A1E, 0x1A1F, 0x1AA0, 0x1AA6, 0x1AA8, 0x1AAD, 0x1B4E, 0x1B4F,
        0x1B5A, 0x1B60, 0x1B7D, 0x1B7F, 0x1BFC, 0x1BFF, 0x1C3B, 0x1C3F, 0x1C7E, 0x1C7F, 0x1CC0, 0x1CC7,
        0x1CD3, 0x1CD3, 0x2016, 0x2017, 0x2022, 0x2025, 0x2027, 0x2027, 0x2030, 0x2038, 0x203B, 0x203E,
        0x2041, 0x2043, 0x2047, 0x2051, 0x2053, 0x2053, 0x2055, 0x205E, 0x2CF9, 0x2CFC, 0x2CFE, 0x2CFF,
        0x2D70, 0x2D70, 0x2E00, 0x2E01, 0x2E06, 0x2E08, 0x2E0B, 0x2E0B, 0x2E0E, 0x2E16, 0x2E18, 0x2E19,
        0x2E1B, 0x2E1B, 0x2E1E, 0x2E1F, 0x2E2A, 0x2E2E, 0x2E30, 0x2E39, 0x2E3C, 0x2E3F, 0x2E41, 0x2E41,
        0x2E43, 0x2E4F, 0x2E52, 0x2E54, 0xA4FE, 0xA4FF, 0xA60D, 0xA60F, 0xA673, 0xA673, 0xA67E, 0xA67E,
        0xA6F2, 0xA6F7, 0xA874, 0xA877, 0xA8CE, 0xA8CF, 0xA8F8, 0xA8FA, 0xA8FC, 0xA8FC, 0xA92E, 0xA92F,
        0xA95F, 0xA95F, 0xA9C1, 0xA9CD, 0xA9DE, 0xA9DF, 0xAA5C, 0xAA5F, 0xAADE, 0xAADF, 0xAAF0, 0xAAF1,
        0xABEB, 0xABEB, 0x10100, 0x10102, 0x1039F, 0x1039F, 0x103D0, 0x103D0, 0x1056F, 0x1056F, 0x10857, 0x10857,
        0x1091F, 0x1091F, 0x1093F, 0x1093F, 0x10A50, 0x10A58, 0x10A7F, 0x10A7F, 0x10AF0, 0x10AF6, 0x10B39, 0x10B3F,
        0x10B99, 0x10B9C, 0x10ED0, 0x10ED0, 0x10F55, 0x10F59, 0x10F86, 0x10F89, 0x11047, 0x1104D, 0x110BB, 0x110BC,
        0x110BE, 0x110C1, 0x11140, 0x11143, 0x11174, 0x11175, 0x111C5, 0x111C8, 0x111CD, 0x111CD, 0x111DB, 0x111DB,
        0x111DD, 0x111DF, 0x11238, 0x1123D, 0x112A9, 0x112A9, 0x113D4, 0x113D8, 0x1144B, 0x1144F, 0x1145A, 0x1145D,
        0x114C6, 0x114C6, 0x115C1, 0x115D7, 0x11641, 0x11643, 0x11660, 0x1166C, 0x116B9, 0x116B9, 0x1173C, 0x1173E,
        0x1183B, 0x1183B, 0x11944, 0x11946, 0x119E2, 0x119E2, 0x11A3F, 0x11A46, 0x11A9A, 0x11A9C, 0x11A9E, 0x11AA2,
        0x11B00, 0x11B09, 0x11BE1, 0x11BE1, 0x11C41, 0x11C45, 0x11C70, 0x11C71, 0x11EF7, 0x11EF8, 0x11F43, 0x11F4F,
        0x11FFF, 0x11FFF, 0x12470, 0x12474, 0x12FF1, 0x12FF2, 0x16A6E, 0x16A6F, 0x16AF5, 0x16AF5, 0x16B37, 0x16B3B,
        0x16B44, 0x16B44, 0x16D6D, 0x16D6F, 0x16E97, 0x16E9A, 0x1BC9F, 0x1BC9F, 0x1DA87, 0x1DA8B, 0x1E5FF, 0x1E5FF,
        0x1E95E, 0x1E95F,
    )

/* UTR #59 Narrow above the BMP: letters and decimal digits, not F/H/W, not Wide.
 * Generated by scripts/generate_autospace_tables.py (Unicode 17.0.0). */
private val SupplementaryLetterRanges =
    intArrayOf(
        0x10000, 0x100FA, 0x10280, 0x102D0, 0x10300, 0x1031F, 0x1032D, 0x10340, 0x10342, 0x10349, 0x10350, 0x10375,
        0x10380, 0x1039D, 0x103A0, 0x103CF, 0x10400, 0x10563, 0x10570, 0x10855, 0x10860, 0x10876, 0x10880, 0x1089E,
        0x108E0, 0x108F5, 0x10900, 0x10915, 0x10920, 0x10939, 0x10940, 0x109B7, 0x109BE, 0x109BF, 0x10A00, 0x10A00,
        0x10A10, 0x10A35, 0x10A60, 0x10A7C, 0x10A80, 0x10A9C, 0x10AC0, 0x10AC7, 0x10AC9, 0x10AE4, 0x10B00, 0x10B35,
        0x10B40, 0x10B55, 0x10B60, 0x10B72, 0x10B80, 0x10B91, 0x10C00, 0x10CF2, 0x10D00, 0x10D23, 0x10D30, 0x10D65,
        0x10D6F, 0x10D85, 0x10E80, 0x10EA9, 0x10EB0, 0x10EC7, 0x10F00, 0x10F1C, 0x10F27, 0x10F45, 0x10F70, 0x10F81,
        0x10FB0, 0x10FC4, 0x10FE0, 0x10FF6, 0x11003, 0x11037, 0x11066, 0x1106F, 0x11071, 0x11072, 0x11075, 0x11075,
        0x11083, 0x110AF, 0x110D0, 0x110F9, 0x11103, 0x11126, 0x11136, 0x1113F, 0x11144, 0x11144, 0x11147, 0x11172,
        0x11176, 0x11176, 0x11183, 0x111B2, 0x111C1, 0x111C4, 0x111D0, 0x111DA, 0x111DC, 0x111DC, 0x11200, 0x1122B,
        0x1123F, 0x11240, 0x11280, 0x112A8, 0x112B0, 0x112DE, 0x112F0, 0x112F9, 0x11305, 0x11339, 0x1133D, 0x1133D,
        0x11350, 0x11350, 0x1135D, 0x11361, 0x11380, 0x113B7, 0x113D1, 0x113D1, 0x113D3, 0x113D3, 0x11400, 0x11434,
        0x11447, 0x1144A, 0x11450, 0x11459, 0x1145F, 0x114AF, 0x114C4, 0x114C5, 0x114C7, 0x115AE, 0x115D8, 0x115DB,
        0x11600, 0x1162F, 0x11644, 0x11659, 0x11680, 0x116AA, 0x116B8, 0x116B8, 0x116C0, 0x1171A, 0x11730, 0x11739,
        0x11740, 0x1182B, 0x118A0, 0x118E9, 0x118FF, 0x1192F, 0x1193F, 0x1193F, 0x11941, 0x11941, 0x11950, 0x119D0,
        0x119E1, 0x119E1, 0x119E3, 0x119E3, 0x11A00, 0x11A00, 0x11A0B, 0x11A32, 0x11A3A, 0x11A3A, 0x11A50, 0x11A50,
        0x11A5C, 0x11A89, 0x11A9D, 0x11A9D, 0x11AB0, 0x11AF8, 0x11BC0, 0x11BE0, 0x11BF0, 0x11C2E, 0x11C40, 0x11C40,
        0x11C50, 0x11C59, 0x11C72, 0x11C8F, 0x11D00, 0x11D30, 0x11D46, 0x11D46, 0x11D50, 0x11D89, 0x11D98, 0x11EF2,
        0x11F02, 0x11F02, 0x11F04, 0x11F33, 0x11F50, 0x11F59, 0x11FB0, 0x11FB0, 0x12000, 0x12399, 0x12480, 0x12FF0,
        0x13000, 0x1342F, 0x13441, 0x13446, 0x13460, 0x1611D, 0x16130, 0x16A69, 0x16A70, 0x16AED, 0x16B00, 0x16B2F,
        0x16B40, 0x16B43, 0x16B50, 0x16B59, 0x16B63, 0x16D6C, 0x16D70, 0x16E7F, 0x16EA0, 0x16F4A, 0x16F50, 0x16F50,
        0x16F93, 0x16F9F, 0x1BC00, 0x1BC99, 0x1CCF0, 0x1CCF9, 0x1D400, 0x1D6C0, 0x1D6C2, 0x1D6DA, 0x1D6DC, 0x1D6FA,
        0x1D6FC, 0x1D714, 0x1D716, 0x1D734, 0x1D736, 0x1D74E, 0x1D750, 0x1D76E, 0x1D770, 0x1D788, 0x1D78A, 0x1D7A8,
        0x1D7AA, 0x1D7C2, 0x1D7C4, 0x1D7FF, 0x1DF00, 0x1DF2A, 0x1E030, 0x1E06D, 0x1E100, 0x1E12C, 0x1E137, 0x1E14E,
        0x1E290, 0x1E2AD, 0x1E2C0, 0x1E2EB, 0x1E2F0, 0x1E2F9, 0x1E4D0, 0x1E4EB, 0x1E4F0, 0x1E5ED, 0x1E5F0, 0x1E5FA,
        0x1E6C0, 0x1E6E2, 0x1E6E4, 0x1E6E5, 0x1E6E7, 0x1E6ED, 0x1E6F0, 0x1E6F4, 0x1E6FE, 0x1E8C4, 0x1E900, 0x1E943,
        0x1E94B, 0x1E959, 0x1EE00, 0x1EEBB, 0x1FBF0, 0x1FBF9,
    )

/* Combining marks (gc=M) above the BMP.
 * Generated by scripts/generate_autospace_tables.py (Unicode 17.0.0). */
private val SupplementaryMarkRanges =
    intArrayOf(
        0x101FD, 0x101FD, 0x102E0, 0x102E0, 0x10376, 0x1037A, 0x10A01, 0x10A0F, 0x10A38, 0x10A3F, 0x10AE5, 0x10AE6,
        0x10D24, 0x10D27, 0x10D69, 0x10D6D, 0x10EAB, 0x10EAC, 0x10EFA, 0x10EFF, 0x10F46, 0x10F50, 0x10F82, 0x10F85,
        0x11000, 0x11002, 0x11038, 0x11046, 0x11070, 0x11070, 0x11073, 0x11074, 0x1107F, 0x11082, 0x110B0, 0x110BA,
        0x110C2, 0x110C2, 0x11100, 0x11102, 0x11127, 0x11134, 0x11145, 0x11146, 0x11173, 0x11173, 0x11180, 0x11182,
        0x111B3, 0x111C0, 0x111C9, 0x111CC, 0x111CE, 0x111CF, 0x1122C, 0x11237, 0x1123E, 0x1123E, 0x11241, 0x11241,
        0x112DF, 0x112EA, 0x11300, 0x11303, 0x1133B, 0x1133C, 0x1133E, 0x1134D, 0x11357, 0x11357, 0x11362, 0x11374,
        0x113B8, 0x113D0, 0x113D2, 0x113D2, 0x113E1, 0x113E2, 0x11435, 0x11446, 0x1145E, 0x1145E, 0x114B0, 0x114C3,
        0x115AF, 0x115C0, 0x115DC, 0x115DD, 0x11630, 0x11640, 0x116AB, 0x116B7, 0x1171D, 0x1172B, 0x1182C, 0x1183A,
        0x11930, 0x1193E, 0x11940, 0x11940, 0x11942, 0x11943, 0x119D1, 0x119E0, 0x119E4, 0x119E4, 0x11A01, 0x11A0A,
        0x11A33, 0x11A39, 0x11A3B, 0x11A3E, 0x11A47, 0x11A47, 0x11A51, 0x11A5B, 0x11A8A, 0x11A99, 0x11B60, 0x11B67,
        0x11C2F, 0x11C3F, 0x11C92, 0x11CB6, 0x11D31, 0x11D45, 0x11D47, 0x11D47, 0x11D8A, 0x11D97, 0x11EF3, 0x11EF6,
        0x11F00, 0x11F01, 0x11F03, 0x11F03, 0x11F34, 0x11F42, 0x11F5A, 0x11F5A, 0x13440, 0x13440, 0x13447, 0x13455,
        0x1611E, 0x1612F, 0x16AF0, 0x16AF4, 0x16B30, 0x16B36, 0x16F4F, 0x16F4F, 0x16F51, 0x16F92, 0x16FE4, 0x16FF1,
        0x1BC9D, 0x1BC9E, 0x1CF00, 0x1CF46, 0x1D165, 0x1D169, 0x1D16D, 0x1D172, 0x1D17B, 0x1D182, 0x1D185, 0x1D18B,
        0x1D1AA, 0x1D1AD, 0x1D242, 0x1D244, 0x1DA00, 0x1DA36, 0x1DA3B, 0x1DA6C, 0x1DA75, 0x1DA75, 0x1DA84, 0x1DA84,
        0x1DA9B, 0x1DAAF, 0x1E000, 0x1E02A, 0x1E08F, 0x1E08F, 0x1E130, 0x1E136, 0x1E2AE, 0x1E2AE, 0x1E2EC, 0x1E2EF,
        0x1E4EC, 0x1E4EF, 0x1E5EE, 0x1E5EF, 0x1E6E3, 0x1E6E3, 0x1E6E6, 0x1E6E6, 0x1E6EE, 0x1E6EF, 0x1E6F5, 0x1E6F5,
        0x1E8D0, 0x1E8D6, 0x1E944, 0x1E94A, 0xE0100, 0xE01EF,
    )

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
 * common Kotlin has no character categories) through [SupplementaryLetterRanges]. With [chinese],
 * narrow punctuation ([ConditionalRanges]) is on the Latin side too.
 */
internal fun raftAutospaceClassOf(codePoint: Int, chinese: Boolean = false): RaftAutospaceClass? =
    when {
        IdeographRanges.rangesContain(codePoint) -> RaftAutospaceClass.Ideograph
        OtherLetterRanges.rangesContain(codePoint) -> null
        ConditionalRanges.rangesContain(codePoint) -> if (chinese) RaftAutospaceClass.Alnum else null
        codePoint < 0x10000 -> if (codePoint.toChar().isLetterOrDigit()) RaftAutospaceClass.Alnum else null
        SupplementaryLetterRanges.rangesContain(codePoint) -> RaftAutospaceClass.Alnum
        else -> null
    }

/**
 * A combining mark (`\p{M}`): it belongs to the character before it, so it is skipped when looking
 * for neighbours (Chrome skips `IsGcMark` characters) and gets the same spacing span as its base.
 */
internal fun isRaftAutospaceMark(codePoint: Int): Boolean =
    if (codePoint < 0x10000) {
        when (codePoint.toChar().category) {
            CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
            else -> false
        }
    } else {
        SupplementaryMarkRanges.rangesContain(codePoint)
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
internal fun hasRaftAutospaceBoundary(
    text: CharSequence,
    isExcluded: ((Int) -> Boolean)? = null,
    chinese: Boolean = false,
): Boolean {
    var previous: RaftAutospaceClass? = null
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        if (!isRaftAutospaceMark(codePoint)) {
            val cls = if (isExcluded != null && isExcluded(i)) null else raftAutospaceClassOf(codePoint, chinese)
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
 * does. [centered] is the platform's spacing model ([raftLetterSpacingIsCentered]); [chinese] as
 * [RaftTextAutospace.chinese].
 */
internal fun raftAutospaceSpans(
    text: CharSequence,
    centered: Boolean = raftLetterSpacingIsCentered,
    isExcluded: ((Int) -> Boolean)? = null,
    lineStartTrimmed: Boolean = raftLetterSpacingTrimmedAtLineStart,
    chinese: Boolean = false,
): List<RaftAutospaceSpan> {
    if (!hasRaftAutospaceBoundary(text, isExcluded, chinese)) return emptyList()
    val atoms = RaftAutospaceAtoms.of(text, isExcluded, chinese)
    return if (centered) atoms.centeredSpans(lineStartTrimmed) else atoms.trailingSpans()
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
     * Android: spacing s on a character draws s/2 before and s/2 after it, so the room between two
     * characters is half the spacing of each. A word is never touched: a Latin letter or digit
     * with a Latin neighbour gets no span, so letters inside a word or number keep their exact
     * positions (and their kerning, which a span would cut, since each span is shaped on its own).
     * Only ideographs, and a lone letter or digit between two ideographs (第2个), are spaced.
     *
     * The spaced characters come in segments (consecutive ones) between characters that are not.
     * In a segment one boundary can't always be exact: with n characters there are n + 1 rooms,
     * and their alternating sum is always 0 (each spacing adds half to the room before and half to
     * the room after). An even run of ideographs between two words (`AI修了3`) can't have 1/8 em on
     * both sides and nothing between. Each segment is therefore solved for the least visible
     * error ([roomWeights]): a boundary off its gap, room between two ideographs, an indent at the
     * start of a line, cost the most; room beside a space, punctuation or the end of the text the
     * least. Spacing goes in [StepsPerGap] steps per gap, chosen by a small dynamic program
     * over the characters within [Reach] of a boundary (farther ones are never worth a span).
     * Where the platform drops the half before a line's first character ([lineStartTrimmed]),
     * the start of the text and of each line costs nothing, like its end.
     */
    fun centeredSpans(lineStartTrimmed: Boolean): List<RaftAutospaceSpan> {
        this.lineStartTrimmed = lineStartTrimmed
        // How far (in atoms) each atom is from the nearest boundary: only atoms within [Reach] of
        // one are spaced, so the work stays a few atoms per boundary however long the run is.
        val near = IntArray(size) { Int.MAX_VALUE }
        var distance = Int.MAX_VALUE
        for (i in 0 until size) {
            if (i > 0 && boundaryAfter(i - 1)) distance = 0 else if (distance != Int.MAX_VALUE) distance++
            near[i] = distance
        }
        distance = Int.MAX_VALUE
        for (i in size - 1 downTo 0) {
            if (boundaryAfter(i)) distance = 0 else if (distance != Int.MAX_VALUE) distance++
            if (distance < near[i]) near[i] = distance
        }
        val spaced =
            BooleanArray(size) { k ->
                near[k] <= Reach &&
                    (classes[k] == 1 || (classes[k] == 2 && k > 0 && k + 1 < size && classes[k - 1] == 1 && classes[k + 1] == 1))
            }
        val spacing = IntArray(size) // in steps
        var k = 0
        while (k < size) {
            if (!spaced[k]) {
                k++
                continue
            }
            val first = k
            while (k < size && spaced[k]) k++
            val last = k - 1
            var hasBoundary = false
            for (j in maxOf(first - 1, 0)..last) if (boundaryAfter(j)) hasBoundary = true
            if (hasBoundary) solveSegment(first, last, spacing)
        }
        val spans = ArrayList<RaftAutospaceSpan>()
        for (i in 0 until size) {
            if (spacing[i] != 0) spans += RaftAutospaceSpan(starts[i], ends[i], spacing[i] * RaftAutospaceGapEm / StepsPerGap)
        }
        return spans
    }

    /** Atoms [first]..[last] (inclusive), every one spaced; the atoms around them have no spacing. */
    private fun solveSegment(first: Int, last: Int, spacing: IntArray) {
        val n = last - first + 1
        val states = 2 * MaxSteps + 1
        // Room r lies before atom first + r (r = n: after the last): what it should get (twice its
        // spacing, in steps) and its weight when it gets more or less.
        val target = IntArray(n + 1)
        val over = LongArray(n + 1)
        val under = LongArray(n + 1)
        for (r in 0..n) roomWeights(first + r - 1, first + r, r, target, over, under)
        fun cost(r: Int, twice: Int): Long {
            val d = (twice - target[r]).toLong()
            return (if (d >= 0) over[r] else under[r]) * d * d
        }
        val from = IntArray(n * states)
        // best[v]: least cost of the rooms up to the current atom, when it has spacing v - MaxSteps.
        var best = LongArray(states) { v -> cost(0, v - MaxSteps) + spanCost(v - MaxSteps) }
        var next = LongArray(states)
        for (i in 1 until n) {
            for (v in 0 until states) {
                var least = Long.MAX_VALUE
                var arg = MaxSteps
                for (u in StepOrder) {
                    val c = best[u] + cost(i, u + v - 2 * MaxSteps)
                    if (c < least) {
                        least = c
                        arg = u
                    }
                }
                next[v] = least + spanCost(v - MaxSteps)
                from[i * states + v] = arg
            }
            val swap = best
            best = next
            next = swap
        }
        var v = MaxSteps
        var least = Long.MAX_VALUE
        for (u in StepOrder) {
            val c = best[u] + cost(n, u - MaxSteps)
            if (c < least) {
                least = c
                v = u
            }
        }
        for (i in n - 1 downTo 0) {
            spacing[first + i] = v - MaxSteps
            if (i > 0) v = from[i * states + v]
        }
    }

    /**
     * The room between atoms [x] and [y] (-1: the start of the text, [size]: its end), as slot [r]:
     * what it should get, twice its spacing in steps (one gap at a boundary, none elsewhere), and
     * per squared step off that, its weight when it gets more ([over]) or less ([under]).
     */
    private fun roomWeights(x: Int, y: Int, r: Int, target: IntArray, over: LongArray, under: LongArray) {
        target[r] = 0
        when {
            y >= size -> {
                over[r] = WeightTextEnd
                under[r] = WeightTextEnd
            }
            x < 0 || lineStart[y] -> {
                over[r] = if (lineStartTrimmed) WeightTextEnd else WeightIndent
                under[r] = if (lineStartTrimmed) WeightTextEnd else WeightOutdent
            }
            boundaryAfter(x) -> {
                target[r] = 2 * StepsPerGap
                over[r] = WeightBoundary
                under[r] = WeightBoundary
            }
            classes[x] == 1 && classes[y] == 1 -> {
                over[r] = WeightCjkRun
                under[r] = 2 * WeightCjkRun
            }
            else -> {
                over[r] = WeightOutside
                under[r] = 4 * WeightOutside
            }
        }
    }

    private var lineStartTrimmed = false

    private fun spanCost(steps: Int): Long = if (steps != 0) SpanCost else 0L

    companion object {
        /** Spacing steps per gap: 1/32 em. */
        const val StepsPerGap = 4

        /** The most spacing one character gets either way: two gaps. */
        const val MaxSteps = 2 * StepsPerGap

        /** Only atoms this close to a boundary (in atoms) are spaced. */
        const val Reach = 4

        /** Step indices (spacing + [MaxSteps]) from no spacing outwards, so a tie keeps the least. */
        private val StepOrder = IntArray(2 * MaxSteps + 1) { i -> MaxSteps + if (i % 2 == 1) -(i + 1) / 2 else i / 2 }

        // Per squared step a room is off. A boundary off its gap and room between two ideographs
        // are what shows; an indent at the start of a line shows too (an outdent much more); room
        // beside a space, punctuation or code shows little, and at the end of the text not at all.
        const val WeightBoundary = 128L
        const val WeightCjkRun = 48L
        const val WeightIndent = 64L
        const val WeightOutdent = 1024L
        const val WeightOutside = 4L
        const val WeightTextEnd = 1L

        // Each span costs something: a long run of ideographs is not spaced character by
        // character to move a small error from one room to another.
        const val SpanCost = 512L

        fun of(text: CharSequence, isExcluded: ((Int) -> Boolean)?, chinese: Boolean): RaftAutospaceAtoms {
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
                    val cls = if (isExcluded != null && isExcluded(i)) null else raftAutospaceClassOf(codePoint, chinese)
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
 *
 * A spaced character's letter spacing comes from a new span, which replaces any the text already
 * has there. So an existing span's own spacing is kept by adding to it: in em, or in sp where
 * the same span gives an sp font size; an sp spacing without one is replaced by the base.
 * [chinese] as [RaftTextAutospace.chinese].
 */
fun AnnotatedString.withRaftAutospace(
    baseLetterSpacingEm: Float = 0f,
    isCode: (SpanStyle) -> Boolean = { it.fontFamily == FontFamily.Monospace },
    codeAnnotationTag: String? = null,
    chinese: Boolean = false,
): AnnotatedString = withRaftAutospace(baseLetterSpacingEm, isCode, codeAnnotationTag, raftLetterSpacingIsCentered, chinese)

internal fun AnnotatedString.withRaftAutospace(
    baseLetterSpacingEm: Float,
    isCode: (SpanStyle) -> Boolean,
    codeAnnotationTag: String?,
    centered: Boolean,
    chinese: Boolean = false,
): AnnotatedString {
    // Cheap exit before looking at spans: no boundary in the characters at all.
    if (!hasRaftAutospaceBoundary(text, chinese = chinese)) return this
    var code: BooleanArray? = null
    fun markCode(start: Int, end: Int) {
        val mask = code ?: BooleanArray(length).also { code = it }
        for (i in start.coerceAtLeast(0) until end.coerceAtMost(length)) mask[i] = true
    }
    spanStyles.forEach { if (isCode(it.item)) markCode(it.start, it.end) }
    if (codeAnnotationTag != null) getStringAnnotations(codeAnnotationTag, 0, length).forEach { markCode(it.start, it.end) }
    val mask = code
    val spans = raftAutospaceSpans(text, centered, mask?.let { m -> { offset: Int -> m[offset] } }, chinese = chinese)
    if (spans.isEmpty()) return this
    val builder = AnnotatedString.Builder(this)
    spans.forEach { span ->
        val base = spanLetterSpacingEm(span.start) ?: baseLetterSpacingEm
        builder.addStyle(SpanStyle(letterSpacing = (base + span.extraEm).em), span.start, span.end)
    }
    return builder.toAnnotatedString()
}

/** The letter spacing, in em, the last span over [offset] that sets one gives it; null for none (or sp without an sp size). */
private fun AnnotatedString.spanLetterSpacingEm(offset: Int): Float? {
    var found: Float? = null
    spanStyles.forEach { range ->
        val spacing = range.item.letterSpacing
        if (offset >= range.start && offset < range.end && spacing.isSpecified) {
            found = if (spacing.isEm || range.item.fontSize.isSp) raftAutospaceBaseEm(range.item.fontSize, spacing) else null
        }
    }
    return found
}

/** [text] with its CJK/Latin gaps as spans, or null when it has none (draw the plain string). */
fun raftAutospacedOrNull(text: String, baseLetterSpacingEm: Float = 0f, chinese: Boolean = false): AnnotatedString? =
    raftAutospacedOrNull(text, baseLetterSpacingEm, raftLetterSpacingIsCentered, chinese)

internal fun raftAutospacedOrNull(text: String, baseLetterSpacingEm: Float, centered: Boolean, chinese: Boolean = false): AnnotatedString? {
    val spans = raftAutospaceSpans(text, centered, chinese = chinese)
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
 * measured in this form too ([spacedForMeasure] outside composition).
 */
@Composable
fun rememberRaftAutospaced(text: AnnotatedString, style: TextStyle, codeAnnotationTag: String? = null): AnnotatedString {
    val autospace = LocalRaftTextAutospace.current ?: return text
    if (autospace.isCode(style.toSpanStyle())) return text
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base, autospace, codeAnnotationTag) {
        text.withRaftAutospace(base, autospace.isCode, codeAnnotationTag, autospace.chinese)
    }
}

/** [rememberRaftAutospaced] for a plain string: null where nothing changes (draw [text] as it is). */
@Composable
fun rememberRaftAutospacedOrNull(text: String, style: TextStyle): AnnotatedString? {
    val autospace = LocalRaftTextAutospace.current ?: return null
    if (autospace.isCode(style.toSpanStyle())) return null
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base, autospace) { raftAutospacedOrNull(text, base, autospace.chinese) }
}

/**
 * [text] as [RaftText] draws it with [style] under this auto spacing (null: off), for a
 * `TextMeasurer` that runs where [rememberRaftAutospaced] can't (a measure lambda, a remembered
 * fit): read [LocalRaftTextAutospace] in composition and pass it here, so the measured width is
 * the drawn one.
 */
fun RaftTextAutospace?.spacedForMeasure(text: String, style: TextStyle): AnnotatedString {
    if (this == null || isCode(style.toSpanStyle())) return AnnotatedString(text)
    return raftAutospacedOrNull(text, raftAutospaceBaseEm(style.fontSize, style.letterSpacing), chinese) ?: AnnotatedString(text)
}

/** [spacedForMeasure] for an [AnnotatedString], as [rememberRaftAutospaced] spaces it. */
fun RaftTextAutospace?.spacedForMeasure(text: AnnotatedString, style: TextStyle, codeAnnotationTag: String? = null): AnnotatedString {
    if (this == null || isCode(style.toSpanStyle())) return text
    return text.withRaftAutospace(raftAutospaceBaseEm(style.fontSize, style.letterSpacing), isCode, codeAnnotationTag, chinese)
}
