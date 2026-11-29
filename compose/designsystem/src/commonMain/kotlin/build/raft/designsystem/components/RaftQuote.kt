package build.raft.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * raft-ui 0.107.4 `quote.recipe.ts` `quoteBar` (`border-l-2 border-line-seam pl-2.5`): the 2dp
 * bar and the 10dp between the bar and the text. Markdown's blockquote, MessageActionCard's
 * reason and MessageQuotedPreview share the same bar on the web.
 */
object RaftQuoteDefaults {
    val BarWidth = 2.dp
    val Gap = 10.dp
}

/**
 * raft-ui 0.107.4 Quote: text someone else wrote, shown outside Markdown (the web's
 * `<blockquote data-slot="quote">`). A 2dp `line-seam` bar runs down its start edge, the text
 * is 10dp past it in `foreground`, upright (`not-italic`), and it takes its whole line
 * (`w-full`). The writer's line breaks and spaces stay (`whitespace-pre-wrap`) and a long word
 * breaks to fit (`wrap-break-word`).
 *
 * The web's quote takes the size of the text around it; Compose has no inherited text style, so
 * pass the surrounding text's [style] (it defaults to `body`, message text). Its colour is
 * always `foreground`, whatever [style] says.
 */
@Composable
fun RaftQuote(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
) {
    RaftQuoteFrame(modifier) {
        RaftText(text = text, style = style.copy(fontStyle = FontStyle.Normal), color = RaftTheme.colors.foreground)
    }
}

/** [RaftQuote] for styled text (links, marks); the same bar, gap and colour. */
@Composable
fun RaftQuote(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
) {
    RaftQuoteFrame(modifier) {
        RaftText(text = text, style = style.copy(fontStyle = FontStyle.Normal), color = RaftTheme.colors.foreground)
    }
}

@Composable
private fun RaftQuoteFrame(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val bar = RaftTheme.colors.lineSeam
    Box(
        modifier
            .fillMaxWidth()
            .drawBehind {
                val width = RaftQuoteDefaults.BarWidth.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRect(bar, topLeft = Offset(x, 0f), size = Size(width, size.height))
            }.padding(start = RaftQuoteDefaults.BarWidth + RaftQuoteDefaults.Gap),
    ) {
        content()
    }
}
