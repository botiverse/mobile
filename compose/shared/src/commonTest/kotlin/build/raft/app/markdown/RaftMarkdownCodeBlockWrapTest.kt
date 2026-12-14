package build.raft.app.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftMarkdownCodeBlockWrapTest {
    @Test
    fun logicalLineCountHandlesLfCrlfCrAndTrailingNewlines() {
        assertEquals(1, raftMarkdownCodeLogicalLineCount(""))
        assertEquals(1, raftMarkdownCodeLogicalLineCount("val x = 1"))
        assertEquals(2, raftMarkdownCodeLogicalLineCount("a\nb"))
        assertEquals(2, raftMarkdownCodeLogicalLineCount("a\r\nb"))
        assertEquals(2, raftMarkdownCodeLogicalLineCount("a\rb"))
        assertEquals(3, raftMarkdownCodeLogicalLineCount("a\r\nb\nc"))
        assertEquals(2, raftMarkdownCodeLogicalLineCount("a\n"))
    }

    @Test
    fun scrollModeDetectsOverflowOnlyWhenWidthExceedsInnerContainer() {
        // Before container width is measured, never flash the wrap button.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = false,
                visualLineCount = 1,
                logicalLineCount = 1,
                didOverflowWidth = false,
                maxLineRightPx = 500f,
                innerWidthPx = 0f,
            ),
        )
        // Within half-pixel tolerance: fits cleanly, no overflow.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = false,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 300.4f,
                innerWidthPx = 300f,
            ),
        )
        // Exceeds inner width by > 0.5px: overflows horizontally.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = false,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 340f,
                innerWidthPx = 300f,
            ),
        )
    }

    @Test
    fun wrapModeKeepsButtonVisibleWhileAnyLogicalLineWrapsOrOverflows() {
        // Short lines do not wrap onto extra visual lines.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 180f,
                innerWidthPx = 300f,
            ),
        )
        // A wrapped line produces more visual lines than logical lines -> keep toggle visible.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 3,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 290f,
                innerWidthPx = 300f,
            ),
        )
        // didOverflowWidth flag also keeps toggle visible.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 1,
                logicalLineCount = 1,
                didOverflowWidth = true,
                maxLineRightPx = 290f,
                innerWidthPx = 300f,
            ),
        )
        // Unbroken line extending past innerWidthPx keeps toggle visible.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 1,
                logicalLineCount = 1,
                didOverflowWidth = false,
                maxLineRightPx = 320f,
                innerWidthPx = 300f,
            ),
        )
    }
}
