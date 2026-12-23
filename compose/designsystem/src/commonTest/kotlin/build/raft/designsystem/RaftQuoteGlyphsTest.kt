package build.raft.designsystem

import androidx.compose.ui.text.font.FontFamily
import build.raft.designsystem.theme.withRaftQuoteGlyphs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Web `Raft Quote Glyphs`: only U+0022 leaves Space Grotesk; the text itself is unchanged. */
class RaftQuoteGlyphsTest {
    private val quote = FontFamily.Serif

    @Test
    fun everyStraightQuoteGetsTheQuoteFaceAndNothingElseDoes() {
        val text = "Scout created #triage:#959 \"Title\" from this message"
        val result = withRaftQuoteGlyphs(text, quote)
        assertEquals(text, result.text)
        val spans = result.spanStyles
        assertEquals(2, spans.size)
        spans.forEach {
            assertEquals(1, it.end - it.start)
            assertEquals('"', text[it.start])
            assertEquals(quote, it.item.fontFamily)
        }
    }

    @Test
    fun curlyQuotesAndPlainTextAreLeftAlone() {
        assertTrue(withRaftQuoteGlyphs("“curly” text", quote).spanStyles.isEmpty())
        assertTrue(withRaftQuoteGlyphs("no quotes", quote).spanStyles.isEmpty())
    }
}
