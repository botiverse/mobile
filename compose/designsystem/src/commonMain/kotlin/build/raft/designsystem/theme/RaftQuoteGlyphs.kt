package build.raft.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import build.raft.designsystem.resources.Res
import build.raft.designsystem.resources.raft_quote_glyphs
import org.jetbrains.compose.resources.Font

/**
 * Web `Raft Quote Glyphs` (slock `fonts.css`): Space Grotesk's straight double quote U+0022 sits too
 * close to its closing curly quote (an opening `"` reads as `”`), so the web paints that one code
 * point from Hanken Grotesk and leaves every other glyph in Space Grotesk. Compose has no
 * per-glyph `unicode-range`, so [withRaftQuoteGlyphs] does the same with a font span on each U+0022;
 * the string itself is unchanged.
 */
@Composable
fun rememberRaftQuoteFamily(): FontFamily {
    val quote = Font(Res.font.raft_quote_glyphs, FontWeight.Normal)
    return remember(quote) { FontFamily(quote) }
}

/** [text] with every straight `"` drawn from [quoteFamily]; the characters are untouched. */
fun withRaftQuoteGlyphs(text: String, quoteFamily: FontFamily): AnnotatedString {
    if ('"' !in text) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        text.forEachIndexed { index, char ->
            if (char == '"') addStyle(SpanStyle(fontFamily = quoteFamily), index, index + 1)
        }
    }
}
