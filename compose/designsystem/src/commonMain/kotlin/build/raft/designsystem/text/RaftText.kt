package build.raft.designsystem.text

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import build.raft.designsystem.components.RaftLinkedText
import build.raft.designsystem.components.raftTextLinks
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme

/**
 * The text primitive of the design system, on `BasicText` rather than Material `Text`:
 * no `LocalTextStyle` / `LocalContentColor` from a Material theme can shift its colour
 * or line height. Colour resolves as [color], else `style.color`, else
 * [LocalRaftContentColor] (CSS `currentColor`); [style] defaults to [RaftTheme]'s
 * `body` (`text-body`, 16/24).
 */
@Composable
fun RaftText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    /** Shrinks the text to fit its bounds (a tab label); null keeps [style]'s size. */
    autoSize: TextAutoSize? = null,
) {
    val resolved = style.resolve(color, textAlign).forCjkLineBox(text)
    // CJK/Latin gaps (RaftAutospace.kt): spans on the string, so only text that has a boundary
    // becomes an AnnotatedString.
    val spaced = rememberRaftAutospacedOrNull(text, resolved)
    if (spaced != null) {
        BasicText(
            text = spaced,
            modifier = modifier,
            style = resolved,
            onTextLayout = onTextLayout,
            overflow = overflow,
            softWrap = softWrap,
            maxLines = maxLines,
            autoSize = autoSize,
        )
        return
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = resolved,
        onTextLayout = onTextLayout,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        autoSize = autoSize,
    )
}

/**
 * [RaftText] for styled spans. Text links appended with
 * [build.raft.designsystem.components.appendRaftTextLink] become TextLinks inside the
 * sentence: its size and line height, their own look, states and click targets.
 */
@Composable
fun RaftText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    /** Placeholders for `appendInlineContent` ranges (e.g. a face inside a one-line preview). */
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
) {
    val links = remember(text) { raftTextLinks(text) }
    val resolved = style.resolve(color, textAlign).forCjkLineBox(text)
    // CJK/Latin gaps (RaftAutospace.kt): letter-spacing spans only, so link ranges stay as found.
    val spaced = rememberRaftAutospaced(text, resolved)
    if (links.isNotEmpty()) {
        RaftLinkedText(spaced, links, modifier, resolved, maxLines, overflow, softWrap, onTextLayout)
        return
    }
    BasicText(
        text = spaced,
        modifier = modifier,
        style = resolved,
        onTextLayout = onTextLayout,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        inlineContent = inlineContent,
    )
}

@Composable
private fun TextStyle.resolve(color: Color, textAlign: TextAlign?): TextStyle {
    val ink =
        when {
            color.isSpecified -> color
            this.color.isSpecified -> this.color
            else -> LocalRaftContentColor.current
        }
    return merge(TextStyle(color = ink, textAlign = textAlign ?: TextAlign.Unspecified))
}
