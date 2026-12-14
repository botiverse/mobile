package build.raft.app.markdown

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftMarkdownCodeBlockWrapTest {
    @Test
    fun reservedEndPaddingMatchesOneAndTwoActionPlates() {
        // 8dp start lead + 28dp Sm button + 5dp inner end inset = 41dp; + 4dp gap + 28dp Sm button = 73dp.
        assertEquals(41.dp, RaftMarkdownCodeBlockOneActionEndPadding)
        assertEquals(73.dp, RaftMarkdownCodeBlockTwoActionEndPadding)
        assertEquals(248f, raftMarkdownCodeBlockAvailableWidthPx(containerWidthPx = 300, startPaddingPx = 11f, endPaddingPx = 41f))
        assertEquals(216f, raftMarkdownCodeBlockAvailableWidthPx(containerWidthPx = 300, startPaddingPx = 11f, endPaddingPx = 73f))
        assertEquals(0f, raftMarkdownCodeBlockAvailableWidthPx(containerWidthPx = 30, startPaddingPx = 11f, endPaddingPx = 41f))
    }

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
    fun scrollModeDetectsOverflowAgainstReservedPlateWidth() {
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
        // Line that fits right up to the 1-button Copy plate (within 0.5px tolerance): no overflow.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = false,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 248.4f,
                innerWidthPx = 248f,
            ),
        )
        // Line that fits full container (300 - 22 = 278px) but enters the 41px Copy plate (> 248px): overflows.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = false,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 260f,
                innerWidthPx = 248f,
            ),
        )
    }

    @Test
    fun wrapModeKeepsButtonVisibleWhileAnyLogicalLineWrapsOrOverflowsAndStabilizesOnResize() {
        // Short lines do not wrap onto extra visual lines.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 180f,
                innerWidthPx = 248f,
            ),
        )
        // A wrapped line produces more visual lines than logical lines -> keep toggle visible (2-button budget 216px).
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 3,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 210f,
                innerWidthPx = 216f,
            ),
        )
        // Once widened so the text unwraps inside the 2-button budget, overflow clears cleanly without oscillating
        // when switching back to the wider 1-button budget.
        assertFalse(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 2,
                logicalLineCount = 2,
                didOverflowWidth = false,
                maxLineRightPx = 260f,
                innerWidthPx = 266f,
            ),
        )
        // didOverflowWidth flag also keeps toggle visible.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 1,
                logicalLineCount = 1,
                didOverflowWidth = true,
                maxLineRightPx = 210f,
                innerWidthPx = 216f,
            ),
        )
        // Unbroken line extending past innerWidthPx keeps toggle visible.
        assertTrue(
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = true,
                visualLineCount = 1,
                logicalLineCount = 1,
                didOverflowWidth = false,
                maxLineRightPx = 240f,
                innerWidthPx = 216f,
            ),
        )
    }
}
