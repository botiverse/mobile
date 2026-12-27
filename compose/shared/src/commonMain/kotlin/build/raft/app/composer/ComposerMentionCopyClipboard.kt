package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard

/**
 * Rewrites plain text inside [entry] with [transform], returning [entry] unchanged when nothing
 * changes or [entry] holds no plain text.
 */
internal expect fun raftRewriteComposerCopyClipEntry(
    entry: ClipEntry,
    transform: (String) -> String,
): ClipEntry

/**
 * Wraps [delegate] so outgoing `setClipEntry` writes pass plain text through [rewritePlainText]
 * while preserving platform clipboard identity requirements (notably `AndroidClipboard` on Android
 * so Compose's `ClipboardPasteState` never throws on text selection).
 */
internal expect fun raftWrapComposerMentionCopyClipboard(
    delegate: Clipboard,
    rewritePlainText: (String) -> String,
): Clipboard

internal class ComposerMentionCopyClipboard(
    private val delegate: Clipboard,
    private val rewritePlainText: (String) -> String,
) : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        delegate.setClipEntry(clipEntry?.let { raftRewriteComposerCopyClipEntry(it, rewritePlainText) })
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val nativeClipboard: NativeClipboard
        get() = delegate.nativeClipboard
}

@Composable
internal fun rememberComposerMentionCopyClipboard(
    delegate: Clipboard,
    rawCopyTracker: ComposerRawCopySelectionTracker,
    isSelectionCollapsed: () -> Boolean,
): Clipboard {
    val currentIsSelectionCollapsed by rememberUpdatedState(isSelectionCollapsed)
    return remember(delegate, rawCopyTracker) {
        raftWrapComposerMentionCopyClipboard(delegate) { copiedText ->
            rawCopyTracker.resolveCopiedPlainText(
                copiedText = copiedText,
                selectionCollapsed = currentIsSelectionCollapsed(),
            )
        }
    }
}
