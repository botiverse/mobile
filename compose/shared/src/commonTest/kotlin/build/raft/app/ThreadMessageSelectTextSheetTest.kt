package build.raft.app

import build.raft.app.thread.ThreadSelectTextMode
import build.raft.app.thread.ThreadSelectTextPressSelection
import build.raft.app.thread.ThreadSelectTextQuoteTarget
import build.raft.app.thread.appendThreadQuoteToComposer
import build.raft.app.thread.threadSelectTextPlainText
import build.raft.app.thread.threadSelectTextQuoteTarget
import build.raft.app.thread.threadSelectTextSheetQuote
import build.raft.app.thread.threadSelectTextSheetSource
import build.raft.app.thread.threadSelectTextSheetText
import kotlin.test.Test
import kotlin.test.assertEquals

/** Select Text sheet (web #11467 + #proj-mobile:#593): Plain Text default, Markdown toggle, Copy and Quote. */
class ThreadMessageSelectTextSheetTest {
    private val markdown = "Ship the **sheet** today.\n\n- Copy\n- Quote"
    private val plainText = "Ship the sheet today.\n\n• Copy\n• Quote"

    @Test
    fun sheetDefaultsToPlainTextAndSupportsMarkdownMode() {
        assertEquals(plainText, threadSelectTextSheetText(markdown))
        assertEquals(plainText, threadSelectTextSheetText(markdown, ThreadSelectTextMode.PlainText))
        assertEquals(markdown, threadSelectTextSheetText(markdown, ThreadSelectTextMode.Markdown))
    }

    @Test
    fun copyTakesTheSelectionElseTheWholeMessageInActiveMode() {
        assertEquals("sheet", threadSelectTextSheetSource(selectedText = "sheet", markdown = markdown))
        assertEquals("**sheet**", threadSelectTextSheetSource(selectedText = "**sheet**", markdown = markdown, mode = ThreadSelectTextMode.Markdown))
        // Nothing selected, or only whitespace (a caret, a stray space): the whole message in the active mode.
        listOf("", " ", "\n\t").forEach { selected ->
            assertEquals(plainText, threadSelectTextSheetSource(selectedText = selected, markdown = markdown))
            assertEquals(plainText, threadSelectTextSheetSource(selectedText = selected, markdown = markdown, mode = ThreadSelectTextMode.PlainText))
            assertEquals(markdown, threadSelectTextSheetSource(selectedText = selected, markdown = markdown, mode = ThreadSelectTextMode.Markdown))
        }
    }

    @Test
    fun quotePrefixesEveryLineOfTheSelectionOrTheWholeMessage() {
        assertEquals("> **sheet** today.", threadSelectTextSheetQuote("**sheet** today.", markdown))
        // A blank line stays a bare `>` so the blockquote is one block (web formatSelectedTextQuote).
        assertEquals(
            "> Ship the **sheet** today.\n>\n> - Copy\n> - Quote",
            threadSelectTextSheetQuote(selectedText = "", markdown = markdown)
        )
        assertEquals("> a\n> b", threadSelectTextSheetQuote("a\r\nb\n\n", markdown))
    }

    @Test
    fun aQuoteReplyIsShownAndCopiedWithoutItsRefLine() {
        // web MessageSelectTextDrawer.tsx:124,141,219 (botiverse/slock #16158): Markdown mode keeps the
        // quote without its `> msg=` line; Plain Text mode also strips the leading `>` marker.
        val reply = "> Status page banner goes live at 9:00 PT\n> msg=c54e1234\n\nCan we move it to 8:30?"
        val shownMarkdown = "> Status page banner goes live at 9:00 PT\n\nCan we move it to 8:30?"
        val shownPlain = "Status page banner goes live at 9:00 PT\n\nCan we move it to 8:30?"
        assertEquals(shownPlain, threadSelectTextSheetText(reply, ThreadSelectTextMode.PlainText))
        assertEquals(shownPlain, threadSelectTextSheetSource(selectedText = "", markdown = reply, mode = ThreadSelectTextMode.PlainText))
        assertEquals(shownMarkdown, threadSelectTextSheetText(reply, ThreadSelectTextMode.Markdown))
        assertEquals(shownMarkdown, threadSelectTextSheetSource(selectedText = "", markdown = reply, mode = ThreadSelectTextMode.Markdown))
        // Quote with nothing selected still reads the Markdown as written: the reply's own words
        // (:151, `buildWholeMessageQuoteExcerpt(markdown)`).
        assertEquals(
            "> Can we move it to 8:30?\n> msg=91c2b8aa",
            threadSelectTextSheetQuote(selectedText = "", markdown = reply, quoteMessageId = "91c2b8aa-2222-4222-8222-222222222222"),
        )
    }

    @Test
    fun plainTextStripsHeadingsEmphasisStrikethroughAndPreservesSnakeCase() {
        val input =
            """
            # Release Summary
            ## Section Two ##
            ### C# Support

            This has ***bold italic***, **bold**, __double__, *italic*, _under_, and ~~struck~~.
            Nested ***bold** and italic* and ***italic* and bold** and **bold *inner***.
            Keep snake_case_identifier, FOO_BAR_BAZ, a_b_c, and 2 * 3 * 4 untouched.
            """.trimIndent()
        val expected =
            """
            Release Summary
            Section Two
            C# Support

            This has bold italic, bold, double, italic, under, and struck.
            Nested bold and italic and italic and bold and bold inner.
            Keep snake_case_identifier, FOO_BAR_BAZ, a_b_c, and 2 * 3 * 4 untouched.
            """.trimIndent()
        assertEquals(expected, threadSelectTextPlainText(input))
    }

    @Test
    fun plainTextKeepsInlineAndFencedCodeVerbatim() {
        val input =
            """
            Run `foo_bar *baz* ~~no~~` or ``use `ticks` here``.

            ```kotlin
            # not a heading
            val snake_case = "**not bold**"
            - not a list
            > not a quote
            ```

            ~~~python
            def run_task():
                return "_verbatim_"
            ~~~
            """.trimIndent()
        val expected =
            """
            Run foo_bar *baz* ~~no~~ or use `ticks` here.

            # not a heading
            val snake_case = "**not bold**"
            - not a list
            > not a quote

            def run_task():
                return "_verbatim_"
            """.trimIndent()
        assertEquals(expected, threadSelectTextPlainText(input))
    }

    @Test
    fun plainTextHandlesLinksImagesBlockquotesListsRulesEscapesRefsAndCjk() {
        val input =
            """
            See [**Raft docs**](https://docs.raft.build/guide_(v2)) and [`code_ref`](https://example.com).
            Banner: ![Architecture **diagram**](https://cdn.example.com/a.png) and ![](https://cdn.example.com/empty.png)done.
            Bare URL: https://example.com/foo_bar_baz?a=1

            > Quoted **line 1**
            > > Nested quote

            - [x] Ship plain text
            - [ ] Follow up with @artin in #wg-live:#71
              - Nested *bullet*
            1. First **step**
            2. Second step

            ---

            Escaped: \*star\*, \_under\_, \#hash, \[brackets\], \`tick\`, \\slash.
            中文：**加粗**、*斜体*、~~删除线~~、[链接](https://example.com)，以及 @Lagoon 和 #proj-mobile。
            """.trimIndent()
        val expected =
            """
            See Raft docs and code_ref.
            Banner: Architecture diagram and done.
            Bare URL: https://example.com/foo_bar_baz?a=1

            Quoted line 1
            Nested quote

            ☑ Ship plain text
            ☐ Follow up with @artin in #wg-live:#71
              • Nested bullet
            1. First step
            2. Second step

            Escaped: *star*, _under_, #hash, [brackets], `tick`, \slash.
            中文：加粗、斜体、删除线、链接，以及 @Lagoon 和 #proj-mobile。
            """.trimIndent()
        assertEquals(expected, threadSelectTextPlainText(input))
    }

    @Test
    fun plainTextCollapsesExtraBlankLinesAndHandlesEmptyInput() {
        assertEquals("", threadSelectTextPlainText(""))
        assertEquals("First\n\nSecond", threadSelectTextPlainText("First\n\n\n\nSecond"))
        assertEquals("First\n\nSecond", threadSelectTextPlainText("First\n   \n---\n   \nSecond"))
        assertEquals("Only line", threadSelectTextPlainText("---\n\nOnly line\n\n---"))
        assertEquals("foo_bar", threadSelectTextPlainText("_foo_bar_"))
        assertEquals("2 * 3 = 6", threadSelectTextPlainText("**2 * 3 = 6**"))
        assertEquals("bold struck", threadSelectTextPlainText("~~**bold struck**~~"))
        assertEquals("~approx~ and ~~~triple~~~", threadSelectTextPlainText("~approx~ and ~~~triple~~~"))
        assertEquals("unmatched *star and **two", threadSelectTextPlainText("unmatched *star and **two"))
        assertEquals("Check docs here!", threadSelectTextPlainText("Check **docs [here](https://a.b/c_d)**!"))
    }

    @Test
    fun quoteLandsAfterTheDraftWithTheCursorOnTheLineBelow() {
        val quote = threadSelectTextSheetQuote("picked", markdown)
        assertEquals("> picked\n\n", appendThreadQuoteToComposer("", quote))
        assertEquals("draft\n\n> picked\n\n", appendThreadQuoteToComposer("draft  \n", quote))
    }

    @Test
    fun quoteGoesToTheComposerOfTheSurfaceTheMessageIsIn() {
        assertEquals(
            ThreadSelectTextQuoteTarget.ChannelComposer,
            threadSelectTextQuoteTarget(RaftThreadSurfaceKind.Channel, composerAvailable = true)
        )
        assertEquals(
            ThreadSelectTextQuoteTarget.ChannelComposer,
            threadSelectTextQuoteTarget(RaftThreadSurfaceKind.DirectMessage, composerAvailable = true)
        )
        assertEquals(
            ThreadSelectTextQuoteTarget.ThreadComposer,
            threadSelectTextQuoteTarget(RaftThreadSurfaceKind.ReplyThread, composerAvailable = true)
        )
        // No composer on the page (not joined, read-only): no Quote at all.
        listOf(RaftThreadSurfaceKind.Channel, RaftThreadSurfaceKind.ReplyThread).forEach { kind ->
            assertEquals(ThreadSelectTextQuoteTarget.None, threadSelectTextQuoteTarget(kind, composerAvailable = false))
        }
    }

    @Test
    fun aButtonUsesTheSelectionSeenWhenItWasPressed() {
        val press = ThreadSelectTextPressSelection()
        var live = "picked"
        press.onPress(live)
        // The tap collapsed the selection before the click arrived.
        live = ""
        assertEquals("picked", press.take { live })
        // Taken once: a later click with no press reads the live selection.
        assertEquals("", press.take { live })
    }

    @Test
    fun nativeSelectionSliceIsOrderedAndClamped() {
        val text = "hello world"
        assertEquals("world", raftNativeSelectedSlice(text, 6, 11))
        assertEquals("world", raftNativeSelectedSlice(text, 11, 6))
        assertEquals("", raftNativeSelectedSlice(text, 3, 3))
        assertEquals("", raftNativeSelectedSlice(text, -1, -1))
        assertEquals("world", raftNativeSelectedSlice(text, 6, 99))
    }
}
