package build.raft.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard

internal actual fun raftRewriteComposerCopyClipEntry(
    entry: ClipEntry,
    transform: (String) -> String,
): ClipEntry {
    val data = entry.clipData
    if (data.itemCount == 0) return entry
    var changed = false
    val items =
        List(data.itemCount) { index ->
            val item = data.getItemAt(index)
            val text = item.text?.toString()
            val rewritten = text?.let(transform)
            if (text == null || rewritten == null || rewritten == text) {
                item
            } else {
                changed = true
                ClipData.Item(rewritten)
            }
        }
    if (!changed) return entry
    val updated = ClipData(data.description, items.first())
    items.drop(1).forEach(updated::addItem)
    return ClipEntry(updated)
}

@SuppressLint("VisibleForTests")
private class AndroidComposerMentionCopyClipboard(
    private val delegate: AndroidClipboard,
    private val rewritePlainText: (String) -> String,
) : AndroidClipboard {
    override val clipboardManager: ClipboardManager
        get() = delegate.clipboardManager

    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        delegate.setClipEntry(clipEntry?.let { raftRewriteComposerCopyClipEntry(it, rewritePlainText) })
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val nativeClipboard: NativeClipboard
        get() = delegate.nativeClipboard
}

@SuppressLint("VisibleForTests")
internal actual fun raftWrapComposerMentionCopyClipboard(
    delegate: Clipboard,
    rewritePlainText: (String) -> String,
): Clipboard =
    if (delegate is AndroidClipboard) {
        AndroidComposerMentionCopyClipboard(delegate, rewritePlainText)
    } else {
        ComposerMentionCopyClipboard(delegate, rewritePlainText)
    }
