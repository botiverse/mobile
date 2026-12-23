package build.raft.app

import build.raft.app.thread.activityCutPreviewCutReference
import build.raft.app.thread.activityCutPreviewMarkdown
import com.tencent.kuiklybase.markdown.model.RaftGFMFlavourDescriptor
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.parser.MarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#743: a cut Activity preview reads like the start of its message. Each expected text is
 * also read by the renderer's own parser, so "closed" means closed for what draws it.
 */
class ThreadActivityCutPreviewMarkdownTest {
    @Test
    fun textWithNothingOpenIsUnchanged() {
        listOf(
            "Plain words, cut…",
            "**Done**: 5*3 and snake_case_name…",
            "- one\n- two…",
            "# Title\nwith [a link](https://raft.build/a) and `code`…",
            "whole, no cut",
            "价格 100 元，**重点。**然后…",
        ).forEach { assertEquals(it, activityCutPreviewMarkdown(it)) }
    }

    @Test
    fun openEmphasisIsClosed() {
        assertCut("Please **read this…", "Please **read this…**", MarkdownElementTypes.STRONG)
        assertCut("这是**重要的事情…", "这是**重要的事情…**", MarkdownElementTypes.STRONG)
        assertCut("- *item one…", "- *item one…*", MarkdownElementTypes.EMPH)
        assertCut("* **Item**: and _more…", "* **Item**: and _more…_", MarkdownElementTypes.EMPH)
        assertCut("was ~~old…", "was ~~old…~~", GFMElementTypes.STRIKETHROUGH)
        assertCut("a **bold _both…", "a **bold _both…_**", MarkdownElementTypes.STRONG, MarkdownElementTypes.EMPH)
        assertCut("**see https://raft.build/a…", "**see https://raft.build/a…**", MarkdownElementTypes.STRONG)
    }

    @Test
    fun aMarkerCutBeforeItsTextOrInItsMiddleLeavesNoStrayStars() {
        assertEquals("Next:…", activityCutPreviewMarkdown("Next: **…"))
        assertCut("a **bold*…", "a **bold…**", MarkdownElementTypes.STRONG)
        assertEquals("a **bold**…", activityCutPreviewMarkdown("a **bold**…"))
    }

    @Test
    fun openCodeIsClosed() {
        assertCut("Run `npm ins…", "Run `npm ins…`", MarkdownElementTypes.CODE_SPAN)
        assertCut("**Run `a * b…", "**Run `a * b…`**", MarkdownElementTypes.STRONG, MarkdownElementTypes.CODE_SPAN)
        assertEquals("Run…", activityCutPreviewMarkdown("Run `…"))
    }

    @Test
    fun anOpenFenceIsClosedWhereItOpened() {
        assertCut("Try:\n```kotlin\nval a = 1…", "Try:\n```kotlin\nval a = 1…\n```", MarkdownElementTypes.CODE_FENCE)
        assertCut("- Try:\n  ```\n  a **b…", "- Try:\n  ```\n  a **b…\n  ```", MarkdownElementTypes.CODE_FENCE)
        assertCut("```\ncode\n``…", "```\ncode\n```\n\n…", MarkdownElementTypes.CODE_FENCE)
        assertEquals("```\ncode\n```\n\n…", activityCutPreviewMarkdown("```\ncode\n```…"))
        // Cut in the opening line: there is no code to show yet.
        assertEquals("Try:…", activityCutPreviewMarkdown("Try:\n```kot…"))
    }

    @Test
    fun halfALinkKeepsItsWordsOnly() {
        assertEquals("See the docs…", activityCutPreviewMarkdown("See [the docs](https://raft.bui…"))
        assertEquals("See the do…", activityCutPreviewMarkdown("See [the do…"))
        assertEquals("**See the docs…**", activityCutPreviewMarkdown("**See [the docs](https://raft.bui…"))
        assertEquals("Look:…", activityCutPreviewMarkdown("Look: ![a screenshot](https://raft.bui…"))
        assertEquals("At https://raft.bui…", activityCutPreviewMarkdown("At <https://raft.bui…"))
    }

    @Test
    fun halfATableRowIsDroppedAndTheTableStays() {
        val table = "| A | B |\n| --- | --- |\n| 1 | 2 |"
        assertCut("$table\n| 3 | fo…", "$table\n\n…", GFMElementTypes.TABLE)
        assertEquals("$table\n\n…", activityCutPreviewMarkdown("$table…"))
        assertCut("| A | B |\n| --- | -…", "| A | B |\n| --- | -\n\n…", GFMElementTypes.TABLE)
        assertCut("| A | B |\n| --…", "| A | B |\n| --- | --- |\n\n…", GFMElementTypes.TABLE)
        assertEquals("Results:…", activityCutPreviewMarkdown("Results:\n\n| Name | Sta…"))
    }

    @Test
    fun aBlockMarkerWithNothingAfterItIsDropped() {
        assertEquals("- one…", activityCutPreviewMarkdown("- one\n-…"))
        assertEquals("Intro…", activityCutPreviewMarkdown("Intro\n\n##…"))
        // Half a rule under a line would make that line a heading.
        assertEquals("Intro…", activityCutPreviewMarkdown("Intro\n--…"))
    }

    @Test
    fun aCutInsideACharacterOrAnEscapeLeavesNoHalf() {
        assertEquals("Nice…", activityCutPreviewMarkdown("Nice \uD83D…"))
        assertEquals("5…", activityCutPreviewMarkdown("5 \\…"))
    }

    @Test
    fun theCutMentionIsNotTakenForAWholeOne() {
        assertEquals("ali", activityCutPreviewCutReference("Thanks @ali…"))
        assertEquals("proj-mobile:#74", activityCutPreviewCutReference("see #proj-mobile:#74…"))
        assertNull(activityCutPreviewCutReference("Thanks @alice for…"))
        assertNull(activityCutPreviewCutReference("Thanks @alice"))
        assertEquals("Thanks **@ali…**", activityCutPreviewMarkdown("Thanks **@ali…"))
    }

    /** Every cut of a message that has everything in it leaves balanced Markdown behind. */
    @Test
    fun anyCutOfARichMessageLeavesNothingOpen() {
        val message =
            "**Plan** for _today_:\n\n1. Read [the *docs*](https://raft.build/docs)\n2. Run `make all`\n\n" +
                "```sh\nmake all\n```\n\n| A | B |\n|---|---|\n| 1 | **2** |\n\nThen ping **@alice**."
        for (end in 1..message.length) {
            val shown = activityCutPreviewMarkdown(message.take(end) + "…")
            assertEquals(0, shown.split("```").lastIndex % 2, "fence open at $end: $shown")
            assertTrue("…" in shown, "the cut shows at $end: $shown")
            if (end > 2) assertFalse(shown.contains("](https") && !shown.contains("docs)"), "half a link at $end: $shown")
        }
    }

    private fun assertCut(preview: String, shown: String, vararg formatted: IElementType) {
        assertEquals(shown, activityCutPreviewMarkdown(preview))
        val types = elementTypes(shown)
        formatted.forEach { assertTrue(it in types, "$it is not read from: $shown") }
    }

    private fun elementTypes(text: String): Set<IElementType> {
        val types = mutableSetOf<IElementType>()
        fun walk(node: ASTNode) {
            types += node.type
            node.children.forEach(::walk)
        }
        walk(MarkdownParser(RaftGFMFlavourDescriptor()).buildMarkdownTreeFromString(text))
        return types
    }
}
