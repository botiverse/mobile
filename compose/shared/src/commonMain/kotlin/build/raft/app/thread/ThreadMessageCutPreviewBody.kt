package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import build.raft.app.markdown.LocalRaftMarkdownFindQuery
import build.raft.app.markdown.LocalRaftMarkdownHighlightSpec
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.RaftMarkdownHighlightSpec
import build.raft.app.markdown.RaftMarkdownInertScope
import build.raft.app.markdown.ThreadMarkdownTag

/**
 * #proj-mobile:#743: a cut Activity preview, formatted like the message that replaces it, so an open
 * does not go from raw marks to formatted text. Nothing in it opens.
 */
@Composable
internal fun ThreadMessageCutPreviewBody(
    preview: String,
    fillWidth: Boolean,
    textStyle: TextStyle,
    highlightedMentions: Set<String>,
    isTagValid: (ThreadMarkdownTag) -> Boolean,
    resolveTagLabel: ((ThreadMarkdownTag) -> String)?,
    findQuery: String? = null,
    highlightSpec: RaftMarkdownHighlightSpec? = null,
) {
    val markdown = remember(preview) { activityCutPreviewMarkdown(preview) }
    val cutReference = remember(preview) { activityCutPreviewCutReference(preview) }
    val isWholeTagValid: (ThreadMarkdownTag) -> Boolean =
        remember(isTagValid, cutReference) {
            { tag ->
                val label = tag.label.trimStart('@', '#')
                (cutReference == null || label.isEmpty() || !cutReference.endsWith(label)) && isTagValid(tag)
            }
        }
    RaftMarkdownInertScope {
        CompositionLocalProvider(
            LocalRaftMarkdownFindQuery provides findQuery,
            LocalRaftMarkdownHighlightSpec provides highlightSpec,
        ) {
            RaftMarkdownBody(
                body = markdown,
                fillWidth = fillWidth,
                textStyle = textStyle,
                highlightedMentions = highlightedMentions,
                isTagValid = isWholeTagValid,
                resolveTagLabel = resolveTagLabel,
            )
        }
    }
}
