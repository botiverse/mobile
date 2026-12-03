package build.raft.app.data

import build.raft.app.markdown.markdownToPreviewText
import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Quote reply Markdown, ported from botiverse/slock `packages/shared/src/quoteReply.test.ts` (staging
 * b0b65a4d1263c9bd39adf28a2f2553c5bacb1913): what reads as a quote block, what the composer writes,
 * and what previews show. The preview text cases (`extractQuoteReplyPreviewText` and the hardened
 * `stripQuoteReplyRefsForPreview`, botiverse/slock #16158) are from staging
 * 87ab82603b3c530eb8d96c4359c8109b662de793, quoteReply.test.ts:187-260, every assertion, same inputs.
 */
class QuoteReplyParserTest {
    @Test
    fun readsQuoteBlocksInOrderWithTheTextAroundThem() {
        val content =
            listOf(
                "@Sage two quick answers:",
                "",
                "> first quoted sentence",
                "> msg=54a733de",
                "",
                "Reply to point 1.",
                "",
                "> second quoted sentence",
                "> second line of quote",
                "> msg=91C2B8AA",
                "",
                "Reply to point 2.",
            ).joinToString("\n")

        assertTrue(hasSameConversationQuoteRef(content))
        assertEquals(
            listOf(
                MessageQuoteSegment.Text("@Sage two quick answers:"),
                MessageQuoteSegment.QuoteBlock(
                    blockIndex = 0,
                    excerpt = "first quoted sentence",
                    refId = "54a733de",
                    rawMarkdown = "> first quoted sentence\n> msg=54a733de",
                ),
                MessageQuoteSegment.Text("Reply to point 1."),
                MessageQuoteSegment.QuoteBlock(
                    blockIndex = 1,
                    excerpt = "second quoted sentence\nsecond line of quote",
                    refId = "91c2b8aa",
                    rawMarkdown = "> second quoted sentence\n> second line of quote\n> msg=91C2B8AA",
                ),
                MessageQuoteSegment.Text("Reply to point 2."),
            ),
            parseMessageQuoteSegments(content),
        )
    }

    @Test
    fun aRefIsAShortIdOrAFullUuidAndNothingElse() {
        val content = "Before the quote.\n> Line one\n> msg=54A733DE-0001-4000-8000-000000000001\n>\nAfter it."
        assertEquals(
            listOf(
                MessageQuoteSegment.Text("Before the quote."),
                MessageQuoteSegment.QuoteBlock(
                    blockIndex = 0,
                    excerpt = "Line one",
                    refId = "54a733de-0001-4000-8000-000000000001",
                    rawMarkdown = "> Line one\n> msg=54A733DE-0001-4000-8000-000000000001\n>",
                ),
                MessageQuoteSegment.Text("After it."),
            ),
            parseMessageQuoteSegments(content),
        )
        // Nine hex digits are no short id: the quote stays a plain one.
        assertFalse(hasSameConversationQuoteRef("> Line one\n> msg=54a733dee"))
    }

    @Test
    fun plainQuotesBareOrCrossChannelRefsAndFencedCodeAreNoQuoteBlocks() {
        val content =
            listOf(
                "> legacy plain quote",
                "",
                "> #proj-frontend msg=f901c2d3",
                "",
                "> msg=54a733de",
                "",
                "```markdown",
                "> code example quote",
                "> msg=54a733de",
                "```",
                "",
                "~~~txt",
                "> tilde fence quote",
                "> msg=deadbeef",
                "~~~",
            ).joinToString("\n")

        val segments = parseMessageQuoteSegments(content)
        assertTrue(segments.none { it is MessageQuoteSegment.QuoteBlock }, "$segments")
        // Nothing to take out: a preview reads it as written.
        assertEquals(content, stripQuoteReplyRefsForPreview(content))
    }

    @Test
    fun theComposerWritesTheExcerptLinesAndTheShortIdRef() {
        val serialized = serializeInlineQuoteReply("Line one\r\n  Line two  \n", "54A733DE-0001-4000-8000-000000000001", "Sounds good.")
        assertEquals("> Line one\n> Line two\n> msg=54a733de\n\nSounds good.", serialized)
        assertEquals("> Just the quote\n> msg=54a733de", serializeInlineQuoteReply("Just the quote", "54a733de-0001-4000-8000-000000000001", " "))
        // It reads back as the same quote.
        val block = parseMessageQuoteSegments(serialized).filterIsInstance<MessageQuoteSegment.QuoteBlock>().single()
        assertEquals("Line one\nLine two", block.excerpt)
        assertEquals("54a733de", block.refId)
    }

    @Test
    fun previewsReadTheQuotesWithoutTheirRefLines() {
        val content = "> first question\n> msg=54a733de\n\nAnswer 1\n\n> second question\n>\n> second line\n> msg=91c2b8aa\n\nAnswer 2"
        assertEquals(
            "> first question\n\nAnswer 1\n\n> second question\n>\n> second line\n\nAnswer 2",
            stripQuoteReplyRefsForPreview(content),
        )
        // The one-line preview every list row, banner and notification reads: the answers, not the
        // questions they quote (web `notificationPlainText` runs `extractQuoteReplyPreviewText`, #16158).
        assertEquals("Answer 1 Answer 2", markdownToPreviewText(content))
    }

    @Test
    fun aPreviewLeadsWithTheReplyAndFallsBackToTheQuote() {
        // Single quote + reply (the web's InlineThreadReplies reproduction).
        val reply =
            serializeInlineQuoteReply(
                "Status page banner goes live at 9:00 PT",
                "c54e1234-1111-4111-8111-111111111111",
                "Can we move it to 8:30 so it's up before the flags flip?",
            )
        assertEquals("Can we move it to 8:30 so it's up before the flags flip?", extractQuoteReplyPreviewText(reply))

        // Multiple leading quotes + reply: what web `serializeInlineQuoteBlocks` writes for them.
        val multiLead = "> Point A\n> msg=11111111\n\n> Point B\n> msg=22222222\n\nAgree with both."
        assertEquals("Agree with both.", extractQuoteReplyPreviewText(multiLead))

        // Interleaved intro + quotes + answers (also `serializeInlineQuoteBlocks`).
        val interleaved =
            "@Sage three quick answers:\n\n> First question\n> msg=54a733de\n\nAnswer 1\n\n> Second question\n> msg=91c2b8aa\n\nAnswer 2"
        assertEquals("@Sage three quick answers:\n\nAnswer 1\n\nAnswer 2", extractQuoteReplyPreviewText(interleaved))

        // Quote only (no reply body): the quote's words, without `>` or `> msg=`.
        val quoteOnly = serializeInlineQuoteReply("Status page banner goes live at 9:00 PT", "c54e1234", "")
        assertEquals("Status page banner goes live at 9:00 PT", extractQuoteReplyPreviewText(quoteOnly))
    }

    @Test
    fun aPreviewCutInsideTheRefOrFoldedToOneLineNeverShowsTheRef() {
        // Multi-line, cut right inside `> msg=c54e1…`.
        assertEquals(
            "Status page banner goes live at 9:00 PT…",
            extractQuoteReplyPreviewText("> Status page banner goes live at 9:00 PT\n> msg=c54e1…"),
        )
        assertEquals(
            "> Status page banner goes live at 9:00 PT…",
            stripQuoteReplyRefsForPreview("> Status page banner goes live at 9:00 PT\n> msg=c54e1…"),
        )

        // One line, whitespace folded (legacy / SQL / search previews), whole and cut inside the ref.
        assertEquals(
            "Can we move it to 8:30?",
            extractQuoteReplyPreviewText("> Status page banner goes live at 9:00 PT > msg=c54e1234 Can we move it to 8:30?"),
        )
        assertEquals(
            "Status page banner goes live at 9:00 PT…",
            extractQuoteReplyPreviewText("> Status page banner goes live at 9:00 PT > msg=c54e1…"),
        )
        assertEquals(
            "> Status page banner goes live at 9:00 PT Can we move it to 8:30?",
            stripQuoteReplyRefsForPreview("> Status page banner goes live at 9:00 PT > msg=c54e1234 Can we move it to 8:30?"),
        )
        assertEquals(
            "> Status page banner goes live at 9:00 PT…",
            stripQuoteReplyRefsForPreview("> Status page banner goes live at 9:00 PT > msg=c54e1…"),
        )
    }

    @Test
    fun plainQuotesCrossChannelRefsAndCodeFencesStayAsWritten() {
        val plainQuote = "> legacy plain quote\n\nMy reply"
        assertEquals(plainQuote, extractQuoteReplyPreviewText(plainQuote))
        val fenced = "```markdown\n> code quote\n> msg=54a733de\n```"
        assertEquals(fenced, extractQuoteReplyPreviewText(fenced))
        assertEquals(fenced, stripQuoteReplyRefsForPreview(fenced))
        val prose = "Check #general msg=54a733de when x > y"
        assertEquals(prose, extractQuoteReplyPreviewText(prose))
    }

    @Test
    fun aWholeMessageQuoteIsItsOwnFirstLineCutAt120() {
        assertEquals(
            WholeMessageQuoteExcerpt(excerpt = "${"a".repeat(120)}…", truncated = true),
            buildWholeMessageQuoteExcerpt("a".repeat(140) + "\nsecond line"),
        )
        // Quoting a reply quotes its own words, not what it quoted.
        val reply = "> ancestor quote\n> msg=11111111\n\nMy own answer here."
        assertEquals("My own answer here.", stripLeadingQuoteReplyBlocks(reply))
        assertEquals(WholeMessageQuoteExcerpt(excerpt = "My own answer here.", truncated = false), buildWholeMessageQuoteExcerpt(reply))
    }

    @Test
    fun serializeInlineQuoteBlocksJoinsInterleavedQuotesAndTextCanonically() {
        val wire =
            serializeInlineQuoteBlocks(
                listOf(
                    InlineQuoteComposeSegment.Text("  Intro line  "),
                    InlineQuoteComposeSegment.Quote("First point\r\nsecond line", "54A733DE-0001-4000-8000-000000000001"),
                    InlineQuoteComposeSegment.Text("Answer 1"),
                    InlineQuoteComposeSegment.Quote("Second point", "91C2B8AA-2222-4222-8222-222222222222"),
                    InlineQuoteComposeSegment.Text(""),
                    InlineQuoteComposeSegment.Quote("Third point", "DEADBEEF-3333-4333-8333-333333333333"),
                    InlineQuoteComposeSegment.Text("Final answer"),
                )
            )
        assertEquals(
            "Intro line\n\n> First point\n> second line\n> msg=54a733de\n\nAnswer 1\n\n> Second point\n> msg=91c2b8aa\n\n> Third point\n> msg=deadbeef\n\nFinal answer",
            wire,
        )
        val parsed = parseMessageQuoteSegments(wire).filterIsInstance<MessageQuoteSegment.QuoteBlock>()
        assertEquals(listOf("54a733de", "91c2b8aa", "deadbeef"), parsed.map { it.refId })
        assertEquals(listOf("First point\nsecond line", "Second point", "Third point"), parsed.map { it.excerpt })
    }

    @Test
    fun quoteChipExcerptPrefixesPartialSelectionsWithoutDoublingEllipsis() {
        assertEquals("…picked words", quoteChipExcerpt("  picked\n  words  ", isPartial = true))
        assertEquals("…already prefixed", quoteChipExcerpt("…already prefixed", isPartial = true))
        assertEquals("…...ascii ellipsis", quoteChipExcerpt("...ascii ellipsis", isPartial = true))
        assertEquals("whole opening line", quoteChipExcerpt("whole\nopening\tline", isPartial = false))
        assertEquals("", quoteChipExcerpt("   \n\t ", isPartial = true))
        assertEquals("hello world", normalizeQuoteExcerptKey("  Hello\r\n   WORLD "))
    }

    @Test
    fun quoteBlockStatusMatchesShortIdOrUuidAndMapsServerPlaceholders() {
        val fullUuid = "5a1e0c3d-7b2f-4e8a-9c41-0d2b6f3e8a01"
        val statuses =
            mapOf(
                "0" to QuoteBlockStatus(index = 0, msgId = "5a1e0c3d", status = QuoteBlockStatusKind.Deleted),
                "1" to QuoteBlockStatus(index = 1, msgId = fullUuid, status = QuoteBlockStatusKind.Edited),
            )
        assertEquals(QuoteBlockStatusKind.Deleted, quoteBlockStatusFor(statuses, 0, fullUuid))
        assertEquals(QuoteBlockStatusKind.Deleted, quoteBlockStatusFor(statuses, 0, "5a1e0c3d"))
        assertEquals(QuoteBlockStatusKind.Edited, quoteBlockStatusFor(statuses, 1, "5a1e0c3d"))
        // Mismatched msgId reads as unavailable so a stale status never leaks across blocks.
        assertEquals(QuoteBlockStatusKind.Unavailable, quoteBlockStatusFor(statuses, 0, "6b2f1d4e"))
        assertNull(quoteBlockStatusFor(statuses, 2, "6b2f1d4e", "real words"))
        // Placeholder excerpts map to their status when no explicit status arrived.
        assertEquals(QuoteBlockStatusKind.Deleted, quotePlaceholderStatus("(quoted message deleted)"))
        assertEquals(QuoteBlockStatusKind.Edited, quotePlaceholderStatus("(quoted text was edited)"))
        assertEquals(QuoteBlockStatusKind.Unavailable, quotePlaceholderStatus("(quoted message unavailable)"))
        assertNull(quotePlaceholderStatus("(quoted message deleted) and more"))
        assertEquals(
            QuoteBlockStatusKind.Unavailable,
            quoteBlockStatusFor(null, 0, "5a1e0c3d", "(quoted message unavailable)"),
        )
        // An explicit status wins over a broadcast placeholder excerpt.
        assertEquals(
            QuoteBlockStatusKind.Deleted,
            quoteBlockStatusFor(statuses, 0, "5a1e0c3d", "(quoted message unavailable)"),
        )
    }

    @Test
    fun splitBareQuoteRefsExtractsBareRefsWhileKeepingFencesAndOtherQuotesUntouched() {
        val fullUuid = "5a1e0c3d-7b2f-4e8a-9c41-0d2b6f3e8a01"
        assertEquals(
            listOf(
                BareQuoteRefSegment.BareRef("5a1e0c3d"),
                BareQuoteRefSegment.Text("reply"),
            ),
            splitBareQuoteRefs("> msg=5a1e0c3d\n\nreply"),
        )
        assertEquals(
            listOf(
                BareQuoteRefSegment.Text("before"),
                BareQuoteRefSegment.BareRef(fullUuid),
                BareQuoteRefSegment.Text("after"),
            ),
            splitBareQuoteRefs("before\n\n>\n> msg=${fullUuid.uppercase()}\n>\nafter"),
        )
        val fenced = "```\n> msg=5a1e0c3d\n```"
        assertEquals(listOf(BareQuoteRefSegment.Text(fenced)), splitBareQuoteRefs(fenced))
        val plainQuote = "> msg=5a1e0c3d is how a quote ends"
        assertEquals(listOf(BareQuoteRefSegment.Text(plainQuote)), splitBareQuoteRefs(plainQuote))
        val twoLines = "> msg=5a1e0c3d\n> msg=6b2f1d4e"
        assertEquals(listOf(BareQuoteRefSegment.Text(twoLines)), splitBareQuoteRefs(twoLines))
        // Shared parser leaves bare refs in Text and does not increment blockIndex.
        val segments = parseMessageQuoteSegments("> msg=5a1e0c3d\n\n> words\n> msg=6b2f1d4e\n\nreply")
        assertEquals(
            listOf("text", "0", "text"),
            segments.map { seg ->
                when (seg) {
                    is MessageQuoteSegment.QuoteBlock -> seg.blockIndex.toString()
                    is MessageQuoteSegment.Text -> "text"
                }
            },
        )
    }
}
