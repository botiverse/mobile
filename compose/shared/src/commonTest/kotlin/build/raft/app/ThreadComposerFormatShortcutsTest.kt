package build.raft.app

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThreadComposerFormatShortcutsTest {
    @Test
    fun matchesAllFiveInlineShortcutsForAppleAndNonApple() {
        assertEquals(
            ThreadComposerInlineFormatTool.Bold,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.B, meta = true, ctrl = false, alt = false, shift = false, apple = true),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Italic,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.I, meta = true, ctrl = false, alt = false, shift = false, apple = true),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Strikethrough,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.X, meta = true, ctrl = false, alt = false, shift = true, apple = true),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Code,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.E, meta = true, ctrl = false, alt = false, shift = false, apple = true),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Link,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.U, meta = true, ctrl = false, alt = false, shift = true, apple = true),
        )

        assertEquals(
            ThreadComposerInlineFormatTool.Bold,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.B, meta = false, ctrl = true, alt = false, shift = false, apple = false),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Strikethrough,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.X, meta = false, ctrl = true, alt = false, shift = true, apple = false),
        )
        assertEquals(
            ThreadComposerInlineFormatTool.Link,
            threadComposerFormatShortcutTool(keyDown = true, key = Key.U, meta = false, ctrl = true, alt = false, shift = true, apple = false),
        )
    }

    @Test
    fun rejectsUnboundModKWrongModifiersAndKeyUp() {
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.K, meta = true, ctrl = false, alt = false, shift = false, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.B, meta = false, ctrl = true, alt = false, shift = false, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.B, meta = true, ctrl = false, alt = false, shift = true, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.X, meta = true, ctrl = false, alt = false, shift = false, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.U, meta = true, ctrl = false, alt = false, shift = false, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = true, key = Key.B, meta = true, ctrl = false, alt = true, shift = false, apple = true))
        assertNull(threadComposerFormatShortcutTool(keyDown = false, key = Key.B, meta = true, ctrl = false, alt = false, shift = false, apple = true))
    }

    @Test
    fun repeatSuppressionTogglesOncePerPhysicalPress() {
        val presses = ThreadComposerFormatShortcutPresses()
        assertTrue(presses.onMatchedKeyDown(Key.B))
        assertFalse(presses.onMatchedKeyDown(Key.B))
        assertTrue(presses.onKeyUp(Key.B))
        assertFalse(presses.onKeyUp(Key.B))
        assertTrue(presses.onMatchedKeyDown(Key.B))
    }

    @Test
    fun shortcutLabelsMatchPlatformConvention() {
        assertEquals("⌘B", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Bold, apple = true))
        assertEquals("Ctrl+B", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Bold, apple = false))
        assertEquals("⌘⇧X", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Strikethrough, apple = true))
        assertEquals("Ctrl+Shift+X", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Strikethrough, apple = false))
        assertEquals("⌘⇧U", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Link, apple = true))
        assertEquals("Ctrl+Shift+U", threadComposerFormatShortcutLabel(ThreadComposerInlineFormatTool.Link, apple = false))
    }
}
