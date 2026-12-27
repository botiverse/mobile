package build.raft.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun raftRewriteComposerCopyClipEntry(
    entry: ClipEntry,
    transform: (String) -> String,
): ClipEntry {
    val transferable = entry.nativeClipEntry as? Transferable ?: return entry
    if (!transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return entry
    val text = runCatching { transferable.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull() ?: return entry
    val rewritten = transform(text)
    return if (rewritten == text) entry else ClipEntry(StringSelection(rewritten))
}

internal actual fun raftWrapComposerMentionCopyClipboard(
    delegate: Clipboard,
    rewritePlainText: (String) -> String,
): Clipboard = ComposerMentionCopyClipboard(delegate, rewritePlainText)
