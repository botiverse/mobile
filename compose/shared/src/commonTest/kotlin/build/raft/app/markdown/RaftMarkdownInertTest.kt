package build.raft.app.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #proj-mobile:#743: links and mentions of a cut preview look like themselves and open nothing. */
class RaftMarkdownInertTest {
    @Test
    fun linksAndMentionsKeepTheirLookAndOpenNothing() {
        val linkLook = SpanStyle(color = Color.Blue)
        val mentionLook = SpanStyle(color = Color.Green)
        val text =
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Ask ") }
                withLink(LinkAnnotation.Clickable("mention", TextLinkStyles(mentionLook)) {}) { append("@alice") }
                append(" about ")
                withLink(LinkAnnotation.Url("https://raft.build", TextLinkStyles(linkLook))) { append("this") }
            }

        val inert = text.withoutRaftMarkdownLinks()

        assertEquals("Ask @alice about this", inert.text)
        assertFalse(inert.hasLinkAnnotations(0, inert.length))
        val looks = inert.spanStyles.associate { inert.text.substring(it.start, it.end) to it.item }
        assertEquals(mentionLook, looks["@alice"])
        assertEquals(linkLook, looks["this"])
        assertTrue(looks["Ask "]?.fontWeight == FontWeight.Bold)
    }
}
