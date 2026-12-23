package build.raft.app.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import build.raft.app.members.LocalRaftMemberPreviewCardSource

/**
 * #proj-mobile:#743: Markdown that is only looked at. Its links, @mentions and references keep their look
 * but open nothing, and its code blocks have no buttons: a cut Activity preview may hold half an address,
 * and the message it stands for replaces it in a moment.
 */
internal val LocalRaftMarkdownInert = staticCompositionLocalOf { false }

@Composable
internal fun RaftMarkdownInertScope(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalRaftMarkdownInert provides true,
        LocalRaftMarkdownLinkLongPress provides null,
        LocalRaftMemberPreviewCardSource provides null,
        content = content,
    )
}

/** This text with every link turned into the plain style it had: nothing in it is a link any more. */
internal fun AnnotatedString.withoutRaftMarkdownLinks(): AnnotatedString {
    val links = getLinkAnnotations(0, length)
    if (links.isEmpty()) return this
    return AnnotatedString.Builder(length)
        .apply {
            append(text)
            spanStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            paragraphStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            getStringAnnotations(0, length).forEach { range ->
                addStringAnnotation(range.tag, range.item, range.start, range.end)
            }
            links.forEach { range -> range.item.styles?.style?.let { addStyle(it, range.start, range.end) } }
        }
        .toAnnotatedString()
}
