package build.raft.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import build.raft.app.data.COMPOSER_LIVE_MARKDOWN_FEATURE_FLAG_KEY
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import kotlinx.coroutines.test.runTest
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class ThreadComposerLiveMarkdownTest {

    private val testTheme =
        LiveMarkdownEditorTheme(
            inkColor = Color.Black,
            linkColor = Color.Blue,
            inlineCodeBackground = Color.LightGray,
            codeBlockBackground = Color.LightGray,
            quoteTextColor = Color.DarkGray,
            listMarkerColor = Color.Gray,
            syntaxDimColor = Color.Black.copy(alpha = 0.5f),
            mentionColor = Color.Black,
            monoFontFamily = FontFamily.Monospace,
            bodyFontSizeSp = 15f,
        )

    private data class CorpusSample(
        val name: String,
        val source: String,
    )

    // All 80 samples from botiverse/slock packages/web/src/features/composer/tests/fixtures/liveMarkdownCorpus.ts
    // (Tenny condition 3: every emitted span must exist in our message AST; never render what the message doesn't).
    private val corpus: List<CorpusSample> =
        listOf(
            CorpusSample("bold", "a **bold** word"),
            CorpusSample("bold with underscores", "a __bold__ word"),
            CorpusSample("italic, both marks", "_one_ and *two*"),
            CorpusSample("strikethrough", "~~gone~~ and ~one~"),
            CorpusSample("inline code", "run `pnpm test` now"),
            CorpusSample("code with a backtick inside", "`` a ` b ``"),
            CorpusSample("nested bold and italic", "**bold _and italic_ text**"),
            CorpusSample("bold inside a link", "[**go** here](https://example.com)"),
            CorpusSample("intraword underscores are not italic", "snake_case_name and foo_bar"),
            CorpusSample("intraword stars are italic", "un*frigging*believable"),
            CorpusSample("unclosed bold stays text", "**not closed"),
            CorpusSample("escaped marks stay text", "\\*\\*not bold\\*\\*"),
            CorpusSample("bold with a space before the close", "**Registration: **203 users"),
            CorpusSample("CJK: bold around quoted text", "中文**“重点”**中文"),
            CorpusSample("CJK: bold before a full stop", "这是**重点**。下一句"),
            CorpusSample("CJK: bold after a comma", "首先，**注意**这个"),
            CorpusSample("CJK: italic in Japanese", "これは*強調*です"),
            CorpusSample("CJK: bold around brackets", "**（注）**说明"),
            CorpusSample("link", "see [the docs](https://example.com/docs)"),
            CorpusSample("parens in a link's URL", "[wiki](https://en.wikipedia.org/wiki/Markdown_(disambiguation))"),
            CorpusSample("parens in a link's text", "[a (b) c](https://example.com)"),
            CorpusSample("link with a title", "[t](https://example.com \"Title\")"),
            CorpusSample("angle-bracket autolink", "<https://example.com>"),
            CorpusSample("bare URL", "go to https://example.com now"),
            CorpusSample("reference link", "[ref][1]\n\n[1]: https://example.com"),
            CorpusSample("headings", "# One\n## Two\n### Three"),
            CorpusSample("heading with bold", "## A **big** deal"),
            CorpusSample("not a heading without the space", "#hashtag"),
            CorpusSample("setext heading", "Title\n====="),
            CorpusSample("quote", "> quoted line\n> second"),
            CorpusSample("nested quote", "> outer\n> > inner"),
            CorpusSample("quote with a list", "> - a\n> - b"),
            CorpusSample("bullet list", "- one\n- two\n- three"),
            CorpusSample("star and plus bullets", "* one\n\n+ two"),
            CorpusSample("ordered list", "1. one\n2. two"),
            CorpusSample("ordered list numbered by the renderer", "1. one\n1. two\n1. three"),
            CorpusSample("ordered list from 3", "3. three\n4. four"),
            CorpusSample("ordered list with parens", "1) one\n2) two"),
            CorpusSample("nested lists", "- a\n  - b\n    - c\n- d"),
            CorpusSample("ordered inside bullet", "- a\n  1. b\n  2. c"),
            CorpusSample("list item with bold", "- **important** item"),
            CorpusSample("task list", "- [ ] todo\n- [x] done"),
            CorpusSample("a dash in text is not a list", "a - b - c"),
            CorpusSample("fenced code", "```js\nconst a = 1;\n```"),
            CorpusSample("marks inside code stay text", "```\n**not bold**\n```"),
            CorpusSample("unclosed fence", "```\ncode to the end"),
            CorpusSample("indented text is not code in messages", "    four spaces"),
            CorpusSample("tilde fence", "~~~\ntext\n~~~"),
            CorpusSample("math is left as source", "inline \$x^2\$ math"),
            CorpusSample("table is left as source", "| a | b |\n|---|---|\n| 1 | 2 |"),
            CorpusSample("raw HTML is text", "<b>not bold</b>"),
            CorpusSample("mention and channel", "@alice see #general"),
            CorpusSample("line breaks", "one\ntwo\n\nthree"),
            CorpusSample("emoji and bold", "🎉 **party** 🎉"),
            CorpusSample("RTL text with bold", "שלום **עולם**"),
            CorpusSample("Raft refs: channel task, thread, message", "see #general:#7, #general:b885b5ae and #general msg=c1d2e3f4"),
            CorpusSample("Raft refs: dm peer", "ask dm:@alice"),
            CorpusSample("a #7 at a line start is no heading", "#7 is the task"),
            CorpusSample("mention and channel in inline code", "`@alice` and `#general`"),
            CorpusSample("mention and channel in bold", "**@alice** and **#general**"),
            CorpusSample("unsafe link: javascript:", "[x](javascript:alert(1))"),
            CorpusSample("unsafe link: data:", "[x](data:text/html,<b>hi</b>)"),
            CorpusSample("dash line under text", "Title\n---"),
            CorpusSample("dash line alone is a divider", "above\n\n---\n\nbelow"),
            CorpusSample("a year starting a line is a list", "2026. was a long year"),
            CorpusSample("an escaped year is not a list", "1986\\. A great year"),
            CorpusSample("while typing: link without a URL", "[text]("),
            CorpusSample("while typing: half a URL", "[text](https://exa"),
            CorpusSample("while typing: unbalanced emphasis", "**a*"),
            CorpusSample("while typing: a lone fence with a language", "```ts"),
            CorpusSample("image syntax", "![alt](https://example.com/a.png)"),
            CorpusSample("code fence in a list item", "- item\n\n  ```\n  code\n  ```"),
            CorpusSample("code fence in a quote", "> ```\n> code\n> ```"),
            CorpusSample("entities", "&amp; and &lt;b&gt;"),
            CorpusSample("two trailing spaces break", "one  \ntwo"),
            CorpusSample("trailing backslash break", "one\\\ntwo"),
            CorpusSample("CJK: underscore emphasis is not italic", "中文_强调_中文"),
            CorpusSample("CJK: double underscore", "中文__重点__中文"),
            CorpusSample("family emoji in bold", "**👨‍👩‍👧‍👦 family**"),
            CorpusSample("combining accent in bold", "**cafe\u0301**"),
        )

    private fun collectAstNodeTypes(node: ASTNode, out: MutableSet<org.intellij.markdown.IElementType>) {
        out += node.type
        node.children.forEach { collectAstNodeTypes(it, out) }
    }

    @Test
    fun corpusNeverRendersWhatMessageAstDoesNotAndPlansCleanlyAtEveryCaret() {
        assertEquals(80, corpus.size)
        for (sample in corpus) {
            val tree = parseComposerMessageMarkdownTree(sample.source)
            val astTypes = mutableSetOf<org.intellij.markdown.IElementType>()
            collectAstNodeTypes(tree, astTypes)

            val spans = threadComposerLiveMarkdownSpans(sample.source, tree)
            for (span in spans) {
                assertTrue(span.from in 0..sample.source.length, "${sample.name}: span.from out of bounds")
                assertTrue(span.to in span.from..sample.source.length, "${sample.name}: span.to out of bounds")
                when (span) {
                    is LiveMarkdownSpan.Inline -> {
                        val expectedAst =
                            when (span.style) {
                                LiveMarkdownInlineStyle.Strong -> MarkdownElementTypes.STRONG
                                LiveMarkdownInlineStyle.Emphasis -> MarkdownElementTypes.EMPH
                                LiveMarkdownInlineStyle.Delete -> GFMElementTypes.STRIKETHROUGH
                                LiveMarkdownInlineStyle.InlineCode -> MarkdownElementTypes.CODE_SPAN
                                LiveMarkdownInlineStyle.Link -> MarkdownElementTypes.INLINE_LINK
                            }
                        assertTrue(expectedAst in astTypes, "${sample.name}: emitted ${span.style} absent from message AST")
                    }
                    is LiveMarkdownSpan.Heading -> {
                        val expectedAst =
                            when (span.depth) {
                                1 -> MarkdownElementTypes.ATX_1
                                2 -> MarkdownElementTypes.ATX_2
                                3 -> MarkdownElementTypes.ATX_3
                                4 -> MarkdownElementTypes.ATX_4
                                5 -> MarkdownElementTypes.ATX_5
                                else -> MarkdownElementTypes.ATX_6
                            }
                        assertTrue(expectedAst in astTypes, "${sample.name}: emitted heading ${span.depth} absent from message AST")
                    }
                    is LiveMarkdownSpan.QuoteLine -> {
                        assertTrue(MarkdownElementTypes.BLOCK_QUOTE in astTypes, "${sample.name}: quote absent from message AST")
                    }
                    is LiveMarkdownSpan.ListMarker -> {
                        val expectedAst =
                            if (span.ordered) MarkdownElementTypes.ORDERED_LIST else MarkdownElementTypes.UNORDERED_LIST
                        assertTrue(expectedAst in astTypes, "${sample.name}: list marker absent from message AST")
                    }
                    is LiveMarkdownSpan.CodeBlock -> {
                        assertTrue(MarkdownElementTypes.CODE_FENCE in astTypes, "${sample.name}: code fence absent from message AST")
                    }
                }
            }

            // Exercise render planning both blurred and focused across start/mid/end carets.
            val probes = listOf(0, sample.source.length / 2, sample.source.length).distinct()
            for (focused in listOf(false, true)) {
                for (pos in probes) {
                    val plan =
                        buildLiveMarkdownRenderPlan(
                            source = sample.source,
                            spans = spans,
                            selection = TextRange(pos),
                            focused = focused,
                            mentionRanges = emptyList(),
                            composingRange = null,
                            theme = testTheme,
                        )
                    val rendered = plan.applyToString(sample.source)
                    assertEquals(plan.outputLength, rendered.length, "${sample.name}: outputLength mismatch")
                    // Disjoint replacements invariant.
                    for (i in 1 until plan.replacements.size) {
                        assertTrue(
                            plan.replacements[i].from >= plan.replacements[i - 1].to,
                            "${sample.name}: overlapping replacements",
                        )
                    }
                    // Disjoint ParagraphStyles invariant (Compose throws if overlapping).
                    for (i in 1 until plan.paragraphStyles.size) {
                        assertTrue(
                            plan.paragraphStyles[i].start >= plan.paragraphStyles[i - 1].end,
                            "${sample.name}: overlapping paragraphStyles",
                        )
                    }
                    // Every style range lies within [0, outputLength].
                    for (style in plan.spanStyles) {
                        assertTrue(style.start in 0 until style.end && style.end <= rendered.length, "${sample.name}: style OOB")
                    }
                }
            }
        }
    }

    @Test
    fun inlineMarksHideOutsideCaretRevealUnderCaretAndHideWhenBlurred() {
        val source = "a **bold** word"
        val spans = threadComposerLiveMarkdownSpans(source)
        assertEquals(1, spans.size)
        val bold = spans.single() as LiveMarkdownSpan.Inline
        assertEquals(LiveMarkdownInlineStyle.Strong, bold.style)

        // Focused with caret outside bold span -> marks hidden, bold style applied to "bold".
        val hiddenPlan =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = spans,
                selection = TextRange(0),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = null,
                theme = testTheme,
            )
        assertEquals("a bold word", hiddenPlan.applyToString(source))
        assertTrue(hiddenPlan.spanStyles.any { it.style.fontWeight == FontWeight.Bold && it.start == 2 && it.end == 6 })

        // Focused with caret inside bold span -> marks revealed dimmed.
        val revealedPlan =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = spans,
                selection = TextRange(5),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = null,
                theme = testTheme,
            )
        assertEquals("a **bold** word", revealedPlan.applyToString(source))
        assertEquals(2, revealedPlan.spanStyles.count { it.style.color == testTheme.syntaxDimColor })

        // Blurred even with caret inside bold span -> marks hidden.
        val blurredPlan =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = spans,
                selection = TextRange(5),
                focused = false,
                mentionRanges = emptyList(),
                composingRange = null,
                theme = testTheme,
            )
        assertEquals("a bold word", blurredPlan.applyToString(source))
    }

    @Test
    fun headingsQuotesListsCodeBlocksAndUnsafeLinksMatchWebRules() {
        // Headings & non-heading hashtag
        val headingSource = "# One\n#hashtag"
        val headingSpans = threadComposerLiveMarkdownSpans(headingSource)
        assertEquals(1, headingSpans.size)
        val h1 = headingSpans.single() as LiveMarkdownSpan.Heading
        assertEquals(1, h1.depth)
        val headingHidden =
            buildLiveMarkdownRenderPlan(headingSource, headingSpans, TextRange(headingSource.length), true, emptyList(), null, testTheme)
        assertEquals("One\n#hashtag", headingHidden.applyToString(headingSource))
        val headingRevealed =
            buildLiveMarkdownRenderPlan(headingSource, headingSpans, TextRange(2), true, emptyList(), null, testTheme)
        assertEquals("# One\n#hashtag", headingRevealed.applyToString(headingSource))

        // Sequential ordered list numbering (1., 1., 1. -> 1., 2., 3.) and bullet list (- -> • )
        val orderedSource = "1. one\n1. two\n1. three"
        val orderedPlan =
            buildLiveMarkdownRenderPlan(
                orderedSource,
                threadComposerLiveMarkdownSpans(orderedSource),
                TextRange(0),
                true,
                emptyList(),
                null,
                testTheme,
            )
        assertEquals("1. one\n2. two\n3. three", orderedPlan.applyToString(orderedSource))

        val bulletSource = "- alpha\n* beta"
        val bulletPlan =
            buildLiveMarkdownRenderPlan(
                bulletSource,
                threadComposerLiveMarkdownSpans(bulletSource),
                TextRange(0),
                true,
                emptyList(),
                null,
                testTheme,
            )
        assertEquals("• alpha\n• beta", bulletPlan.applyToString(bulletSource))

        // Task list, unsafe links, quote with code fence, setext heading, table, math, indented code stay source
        assertTrue(threadComposerLiveMarkdownSpans("[x](javascript:alert(1))").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("[x](data:text/html,hi)").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("> ```\n> code\n> ```").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("Title\n=====").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("| a | b |\n|---|---|\n| 1 | 2 |").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("inline \$x^2\$ math").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("    four spaces").isEmpty())
        assertTrue(threadComposerLiveMarkdownSpans("- [ ] todo\n- [x] done").none { it is LiveMarkdownSpan.ListMarker })

        // Safe link hides brackets + URL when unfocused and keeps bold inside label
        val linkSource = "see [**go** here](https://example.com)"
        val linkPlan =
            buildLiveMarkdownRenderPlan(
                linkSource,
                threadComposerLiveMarkdownSpans(linkSource),
                TextRange(0),
                true,
                emptyList(),
                null,
                testTheme,
            )
        assertEquals("see go here", linkPlan.applyToString(linkSource))
        assertTrue(linkPlan.spanStyles.any { it.style.textDecoration == TextDecoration.Underline && it.start == 4 && it.end == 11 })
        assertTrue(linkPlan.spanStyles.any { it.style.fontWeight == FontWeight.Bold && it.start == 4 && it.end == 6 })

        // Italic & strikethrough
        val fmtSource = "_it_ ~~del~~"
        val fmtPlan =
            buildLiveMarkdownRenderPlan(
                fmtSource,
                threadComposerLiveMarkdownSpans(fmtSource),
                TextRange(fmtSource.length),
                false,
                emptyList(),
                null,
                testTheme,
            )
        assertEquals("it del", fmtPlan.applyToString(fmtSource))
        assertTrue(fmtPlan.spanStyles.any { it.style.fontStyle == FontStyle.Italic })
        assertTrue(fmtPlan.spanStyles.any { it.style.textDecoration == TextDecoration.LineThrough })
    }

    @Test
    fun imeFreezePreservesComposingRegionWithoutReparseOrMarkCollapse() {
        val controller = ThreadComposerLiveMarkdownController(testTheme)
        val initial = "**first**\nsecond"
        val preSpans = controller.spansForTransformation(initial, activeComposing = null)
        assertEquals(1, preSpans.size)

        // While composing on line 2 (`second` -> `second**ni`), controller does NOT re-parse line 2
        // and keeps earlier pre-composition span intact while leaving composing region untouched.
        val composingSource = "**first**\nsecond**ni**"
        val frozenSpans = controller.spansForTransformation(composingSource, activeComposing = TextRange(16, 22))
        assertEquals(1, frozenSpans.size)
        assertEquals(0, frozenSpans.single().from)

        // Marks overlapping composingRange are never hidden.
        val composingPlan =
            buildLiveMarkdownRenderPlan(
                source = "hi **中文**",
                spans = threadComposerLiveMarkdownSpans("hi **中文**"),
                selection = TextRange(0),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = TextRange(5, 7),
                theme = testTheme,
            )
        assertEquals("hi **中文**", composingPlan.applyToString("hi **中文**"))

        // Once composition ends, full live parsing immediately picks up the new bold span.
        val postSpans = controller.spansForTransformation(composingSource, activeComposing = null)
        assertEquals(2, postSpans.size)
    }

    @Test
    fun listEnterBackspaceAndAtomicMentionBackspaceFollowKirbyRules() {
        // Enter on bullet item continues bullet list
        val bulletEnter = assertNotNull(threadComposerLiveMarkdownContinueList("- hello", TextRange(7)))
        assertEquals("\n- ", bulletEnter.insert)
        assertEquals(10, bulletEnter.nextCaret)

        // Enter on ordered item increments number and keeps delimiter
        val orderedEnter = assertNotNull(threadComposerLiveMarkdownContinueList("  3) item", TextRange(9)))
        assertEquals("\n  4) ", orderedEnter.insert)

        // Enter on empty list item clears back to paragraph
        val emptyExit = assertNotNull(threadComposerLiveMarkdownContinueList("- ", TextRange(2)))
        assertEquals(0, emptyExit.replaceStart)
        assertEquals(2, emptyExit.replaceEnd)
        assertEquals("", emptyExit.insert)
        assertEquals(0, emptyExit.nextCaret)

        // Enter inside a fenced code block does NOT continue a list
        val fenced = "```\n- not a list\n```"
        assertNull(threadComposerLiveMarkdownContinueList(fenced, TextRange(16)))

        // Backspace right after list marker removes marker
        val exitList = assertNotNull(threadComposerLiveMarkdownExitListOnBackspace("  - hello", TextRange(4)))
        assertEquals(2, exitList.replaceStart)
        assertEquals(4, exitList.replaceEnd)
        assertEquals("", exitList.insert)
        assertEquals(2, exitList.nextCaret)

        // Atomic Backspace on picked mention deletes whole @handle, ignores unpicked @bob and code spans
        val mentionText = "hi @alice and `@alice` and @bob"
        val deleteAlice =
            assertNotNull(
                threadComposerLiveMarkdownDeleteMentionOnBackspace(
                    source = mentionText,
                    selection = TextRange(9),
                    mentionNames = listOf("alice"),
                ),
            )
        assertEquals(3, deleteAlice.replaceStart)
        assertEquals(9, deleteAlice.replaceEnd)
        assertEquals("", deleteAlice.insert)
        assertNull(
            threadComposerLiveMarkdownDeleteMentionOnBackspace(
                source = mentionText,
                selection = TextRange(21),
                mentionNames = listOf("alice"),
            ),
        )
        assertNull(
            threadComposerLiveMarkdownDeleteMentionOnBackspace(
                source = mentionText,
                selection = TextRange(mentionText.length),
                mentionNames = listOf("alice"),
            ),
        )

        // CJK suffix boundary for structured mention ranges
        val cjkMentions = composerStructuredMentionRanges("请问@alice你好", listOf("alice"))
        assertEquals(listOf(LiveMarkdownSourceRange(2, 8)), cjkMentions)
    }

    @Test
    fun activationGateAndServerFeatureFlagDefaultOff() = runTest {
        assertFalse(threadComposerLiveMarkdownActive(false, expanded = true, finePointer = true, segmented = false, plainText = false))
        assertFalse(threadComposerLiveMarkdownActive(true, expanded = false, finePointer = true, segmented = false, plainText = false))
        assertFalse(threadComposerLiveMarkdownActive(true, expanded = true, finePointer = false, segmented = false, plainText = false))
        assertFalse(threadComposerLiveMarkdownActive(true, expanded = true, finePointer = true, segmented = true, plainText = false))
        assertFalse(threadComposerLiveMarkdownActive(true, expanded = true, finePointer = true, segmented = false, plainText = true))
        assertTrue(threadComposerLiveMarkdownActive(true, expanded = true, finePointer = true, segmented = false, plainText = false))

        val server = ServerId("srv-live-md")
        val flagsOff =
            SharedServerFeatureFlags(
                object : RaftFeatureFlagsApi {
                    override suspend fun evaluate(serverId: ServerId, keys: List<String>) =
                        HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
                },
            )
        // Unresolved and missing flags both evaluate OFF.
        assertFalse(flagsOff.isComposerLiveMarkdownEnabled(null))
        assertFalse(flagsOff.isComposerLiveMarkdownEnabled(server))
        flagsOff.prefetch(server)
        assertFalse(flagsOff.isComposerLiveMarkdownEnabled(server))

        val flagsOn =
            SharedServerFeatureFlags(
                object : RaftFeatureFlagsApi {
                    override suspend fun evaluate(serverId: ServerId, keys: List<String>) =
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"evaluations":[{"key":"$COMPOSER_LIVE_MARKDOWN_FEATURE_FLAG_KEY","enabled":true,"reason":"rule_match"}]}""",
                        )
                },
            )
        assertFalse(flagsOn.isComposerLiveMarkdownEnabled(server))
        flagsOn.prefetch(server)
        assertTrue(flagsOn.isComposerLiveMarkdownEnabled(server))
    }
}
