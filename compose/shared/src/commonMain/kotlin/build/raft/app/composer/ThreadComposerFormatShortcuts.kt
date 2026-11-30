package build.raft.app

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/*
 * Hardware keyboard shortcuts for the composer's 5 inline format tools (botiverse/slock #17601 / #716):
 * - Bold: ⌘B / Ctrl+B
 * - Italic: ⌘I / Ctrl+I
 * - Strikethrough: ⌘⇧X / Ctrl+Shift+X
 * - Code: ⌘E / Ctrl+E
 * - Link: ⌘⇧U / Ctrl+Shift+U (⌘K / Ctrl+K remains reserved for global Search)
 */

internal fun threadComposerFormatShortcutTool(
    keyDown: Boolean,
    key: Key,
    meta: Boolean,
    ctrl: Boolean,
    alt: Boolean,
    shift: Boolean,
    apple: Boolean,
): ThreadComposerInlineFormatTool? {
    if (!keyDown || alt) return null
    val modPressed = if (apple) meta && !ctrl else ctrl && !meta
    if (!modPressed) return null
    return when {
        key == Key.B && !shift -> ThreadComposerInlineFormatTool.Bold
        key == Key.I && !shift -> ThreadComposerInlineFormatTool.Italic
        key == Key.X && shift -> ThreadComposerInlineFormatTool.Strikethrough
        key == Key.E && !shift -> ThreadComposerInlineFormatTool.Code
        key == Key.U && shift -> ThreadComposerInlineFormatTool.Link
        else -> null
    }
}

internal fun threadComposerFormatShortcutLabel(
    tool: ThreadComposerInlineFormatTool,
    apple: Boolean,
): String =
    when (tool) {
        ThreadComposerInlineFormatTool.Bold -> if (apple) "⌘B" else "Ctrl+B"
        ThreadComposerInlineFormatTool.Italic -> if (apple) "⌘I" else "Ctrl+I"
        ThreadComposerInlineFormatTool.Strikethrough -> if (apple) "⌘⇧X" else "Ctrl+Shift+X"
        ThreadComposerInlineFormatTool.Code -> if (apple) "⌘E" else "Ctrl+E"
        ThreadComposerInlineFormatTool.Link -> if (apple) "⌘⇧U" else "Ctrl+Shift+U"
    }

/**
 * Tracks physical keys currently taken by a composer format shortcut so holding a key toggles once
 * per press and never leaks its release or repeats into the editor.
 */
internal class ThreadComposerFormatShortcutPresses {
    private val held = mutableSetOf<Key>()

    /** Returns `true` if this is the initial press (caller should toggle), `false` if it's a key repeat. */
    fun onMatchedKeyDown(key: Key): Boolean = held.add(key)

    /** Releases a previously held shortcut key; returns `true` when the release should be consumed. */
    fun onKeyUp(key: Key): Boolean = held.remove(key)

    fun clear() {
        held.clear()
    }
}

internal fun Modifier.threadComposerFormatShortcuts(
    enabled: Boolean,
    apple: Boolean,
    isComposing: () -> Boolean,
    presses: ThreadComposerFormatShortcutPresses,
    onToggleFormat: (ThreadComposerInlineFormatTool) -> Unit,
): Modifier =
    onPreviewKeyEvent { event ->
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (!enabled || isComposing()) return@onPreviewKeyEvent false
                val tool =
                    threadComposerFormatShortcutTool(
                        keyDown = true,
                        key = event.key,
                        meta = event.isMetaPressed,
                        ctrl = event.isCtrlPressed,
                        alt = event.isAltPressed,
                        shift = event.isShiftPressed,
                        apple = apple,
                    ) ?: return@onPreviewKeyEvent false
                if (presses.onMatchedKeyDown(event.key)) {
                    onToggleFormat(tool)
                }
                true
            }
            KeyEventType.KeyUp -> presses.onKeyUp(event.key)
            else -> false
        }
    }
