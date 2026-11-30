package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of web `composerFormatToggle.test.ts` (botiverse/slock #17609 / #717): verifies AST-driven
 * toggle-on/off, partial-span splits, renderer verification fallbacks, caret step-in/out, empty
 * pairs, tables, task lists, code fences, math atoms, and active-format detection.
 */
class ThreadComposerFormatToggleTest {
    /**
     * Parses a test fixture with `{` / `}` marking selection (or `|` marking a collapsed caret),
     * runs [threadComposerFormatToggleEdit], and renders the resulting text with markers restored.
     */
    private fun toggle(marked: String, tool: ThreadComposerInlineFormatTool): String? {
        val (value, start, end) = parseMarked(marked)
        val edit = threadComposerFormatToggleEdit(value, start, end, tool) ?: return null
        return formatMarked(edit.nextValue, edit.selectionStart, edit.selectionEnd)
    }

    private fun active(marked: String): Set<ThreadComposerInlineFormatTool> {
        val (value, start, end) = parseMarked(marked)
        return threadComposerActiveFormats(value, start, end)
    }

    private fun parseMarked(marked: String): Triple<String, Int, Int> {
        val pipe = marked.indexOf('|')
        if (pipe >= 0) {
            val clean = marked.removeRange(pipe, pipe + 1)
            return Triple(clean, pipe, pipe)
        }
        val open = marked.indexOf('{')
        val close = marked.indexOf('}')
        require(open >= 0 && close > open) { "Expected | or {..} in: $marked" }
        val clean = marked.substring(0, open) + marked.substring(open + 1, close) + marked.substring(close + 1)
        return Triple(clean, open, close - 1)
    }

    private fun formatMarked(value: String, start: Int, end: Int): String =
        if (start == end) {
            value.substring(0, start) + "|" + value.substring(start)
        } else {
            value.substring(0, start) + "{" + value.substring(start, end) + "}" + value.substring(end)
        }

    @Test
    fun wrapsAndUnwrapsSelection() {
        assertEquals("**{hello}**", toggle("{hello}", ThreadComposerInlineFormatTool.Bold))
        assertEquals("{hello}", toggle("**{hello}**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("{hello}", toggle("{**hello**}", ThreadComposerInlineFormatTool.Bold))
        assertEquals("_{hello}_", toggle("{hello}", ThreadComposerInlineFormatTool.Italic))
        assertEquals("{hello}", toggle("*{hello}*", ThreadComposerInlineFormatTool.Italic))
        assertEquals("~~{hello}~~", toggle("{hello}", ThreadComposerInlineFormatTool.Strikethrough))
        assertEquals("{hello}", toggle("~~{hello}~~", ThreadComposerInlineFormatTool.Strikethrough))
        assertEquals("`{code}`", toggle("{code}", ThreadComposerInlineFormatTool.Code))
        assertEquals("{code}", toggle("`{code}`", ThreadComposerInlineFormatTool.Code))
        assertEquals("[{site}](https://)", toggle("{site}", ThreadComposerInlineFormatTool.Link))
        assertEquals("{site}", toggle("[{site}](https://example.com)", ThreadComposerInlineFormatTool.Link))
    }

    @Test
    fun splitsSpanWhenRemovingMiddleAndFallsBackToWholeSpanWhenSplitWouldNotRender() {
        assertEquals("**hello** {world}", toggle("**hello {world}**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("**a** {b} **c**", toggle("**a {b} c**", ThreadComposerInlineFormatTool.Bold))
        // `**foo-**` would not parse as bold in CommonMark, so removal unwraps the whole span.
        assertEquals("foo-{bar}-baz", toggle("**foo-{bar}-baz**", ThreadComposerInlineFormatTool.Bold))
    }

    @Test
    fun mergesTouchingAndOverlappingSpansAndPreservesLinkUrl() {
        assertEquals("**{foobar}**", toggle("{foo}**bar**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("**{a b c}**", toggle("{a **b** c}", ThreadComposerInlineFormatTool.Bold))
        assertEquals("**{a b}**", toggle("**a**{ }**b**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("[{see docs}](https://docs.raft.build)", toggle("{see [docs](https://docs.raft.build)}", ThreadComposerInlineFormatTool.Link))
    }

    @Test
    fun italicUsesStarNextToWordCharactersAndRetriesWithStarWhenUnderscoreFails() {
        assertEquals("foo*{bar}*baz", toggle("foo{bar}baz", ThreadComposerInlineFormatTool.Italic))
        assertEquals("*{a}*_b_", toggle("{a}_b_", ThreadComposerInlineFormatTool.Italic))
    }

    @Test
    fun caretEmptyPairsStepInOutAndMiddleUnwrap() {
        assertEquals("**|**", toggle("|", ThreadComposerInlineFormatTool.Bold))
        assertEquals("|", toggle("**|**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("|", toggle("[|](https://)", ThreadComposerInlineFormatTool.Link))
        // `**|**` is bold's empty pair, not italic's; `**ab*|***` is italic's empty pair at end of bold.
        assertEquals("**ab|**", toggle("**ab*|***", ThreadComposerInlineFormatTool.Italic))
        assertEquals("**word**|", toggle("**word|**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("**word|**", toggle("**word**|", ThreadComposerInlineFormatTool.Bold))
        assertEquals("|**word**", toggle("**|word**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("**|word**", toggle("|**word**", ThreadComposerInlineFormatTool.Bold))
        assertEquals("wo|rd", toggle("**wo|rd**", ThreadComposerInlineFormatTool.Bold))
        // Caret inside inline code formats the code span whole with bold.
        assertEquals("**`co|de`**", toggle("`co|de`", ThreadComposerInlineFormatTool.Bold))
    }

    @Test
    fun activeFormatsMatchCaretAndSelectionRules() {
        assertEquals(setOf(ThreadComposerInlineFormatTool.Bold), active("**|**"))
        assertEquals(setOf(ThreadComposerInlineFormatTool.Bold), active("**wo|rd**"))
        assertEquals(setOf(ThreadComposerInlineFormatTool.Bold), active("**word|**"))
        assertEquals(emptySet(), active("**word**|"))
        assertEquals(setOf(ThreadComposerInlineFormatTool.Bold, ThreadComposerInlineFormatTool.Italic), active("{***both***}"))
        assertEquals(emptySet(), active("plain|text"))
    }

    private fun toggleSubstring(value: String, part: String, tool: ThreadComposerInlineFormatTool): String? {
        val start = value.indexOf(part)
        require(start >= 0) { "Expected '$part' in: $value" }
        val edit = threadComposerFormatToggleEdit(value, start, start + part.length, tool) ?: return null
        return formatMarked(edit.nextValue, edit.selectionStart, edit.selectionEnd)
    }

    @Test
    fun skipsBlockMarkersTaskCheckboxesCodeFencesAndTableBoundaries() {
        assertEquals("- [ ] **{task}**", toggle("- [ ] {task}", ThreadComposerInlineFormatTool.Bold))
        assertNull(toggle("```\n{code}\n```", ThreadComposerInlineFormatTool.Bold))
        assertEquals(
            "| **{cell}** | b |\n| --- | --- |",
            toggleSubstring("| cell | b |\n| --- | --- |", "cell", ThreadComposerInlineFormatTool.Bold),
        )
        assertEquals(
            "| {cell} | b |\n| --- | --- |",
            toggleSubstring("| **cell** | b |\n| --- | --- |", "cell", ThreadComposerInlineFormatTool.Bold),
        )
        assertNull(toggleSubstring("| a | b |\n| --- | --- |", "a | b", ThreadComposerInlineFormatTool.Bold))
        assertNull(toggleSubstring("| a | b |\n| --- | --- |", "---", ThreadComposerInlineFormatTool.Bold))
    }

    @Test
    fun caretStepOutProducesZeroTextEdit() {
        val edit = assertNotNull(threadComposerFormatToggleEdit("**word**", 6, 6, ThreadComposerInlineFormatTool.Bold))
        assertEquals(8, edit.start)
        assertEquals(8, edit.end)
        assertTrue(edit.text.isEmpty())
        assertEquals("**word**", edit.nextValue)
        assertEquals(8, edit.selectionStart)
        assertEquals(8, edit.selectionEnd)
    }
}
