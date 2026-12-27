package build.raft.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun raftRewriteComposerCopyClipEntry(
    entry: ClipEntry,
    transform: (String) -> String,
): ClipEntry {
    val text = entry.getPlainText() ?: return entry
    val rewritten = transform(text)
    return if (rewritten == text) entry else ClipEntry.withPlainText(rewritten)
}

internal actual fun raftWrapComposerMentionCopyClipboard(
    delegate: Clipboard,
    rewritePlainText: (String) -> String,
): Clipboard = ComposerMentionCopyClipboard(delegate, rewritePlainText)
