package build.raft.app.markdown

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import build.raft.app.model.TaskStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RaftInlineBoxStyleTest {

    @Test
    fun singleLineChipGeometryMatchesExplicitPaddingExactly() {
        val taskBox = raftMarkdownTaskChipStyle(TaskStatus.InProgress).box
        assertEquals(0f, taskBox.paddingStart.value)
        assertEquals(0f, taskBox.paddingEnd.value)
        val (taskLeft, taskRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 24f,
                segmentRight = 180f,
                isFirst = true,
                isLast = true,
                paddingStartPx = 0f,
                paddingEndPx = 0f,
                splitEdgePaddingPx = 9f,
            )
        assertEquals(24f, taskLeft)
        assertEquals(180f, taskRight)

        val (refLeft, refRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 30f,
                segmentRight = 140f,
                isFirst = true,
                isLast = true,
                paddingStartPx = 18f,
                paddingEndPx = 18f,
                splitEdgePaddingPx = 9f,
            )
        assertEquals(12f, refLeft)
        assertEquals(158f, refRight)
    }

    @Test
    fun wrappedChipSegmentsKeepOuterPaddingAndAddBreathingRoomOnBrokenInnerEdges() {
        val splitPx = 9f
        // First wrapped fragment: keeps start padding (0f for task chip), adds breathing room on broken right edge.
        val (firstLeft, firstRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 20f,
                segmentRight = 280f,
                isFirst = true,
                isLast = false,
                paddingStartPx = 0f,
                paddingEndPx = 0f,
                splitEdgePaddingPx = splitPx,
            )
        assertEquals(20f, firstLeft)
        assertEquals(289f, firstRight)

        // Middle wrapped fragment: breathing room on both broken inner edges.
        val (midLeft, midRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 0f,
                segmentRight = 260f,
                isFirst = false,
                isLast = false,
                paddingStartPx = 18f,
                paddingEndPx = 18f,
                splitEdgePaddingPx = splitPx,
            )
        assertEquals(-9f, midLeft)
        assertEquals(269f, midRight)

        // Last wrapped fragment: breathing room on broken left edge, keeps explicit end padding.
        val (lastLeft, lastRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 0f,
                segmentRight = 120f,
                isFirst = false,
                isLast = true,
                paddingStartPx = 18f,
                paddingEndPx = 18f,
                splitEdgePaddingPx = splitPx,
            )
        assertEquals(-9f, lastLeft)
        assertEquals(138f, lastRight)
    }

    @Test
    fun wrappedInlineCodeWithoutChipMarginKeepsFlushInnerEdges() {
        val (firstLeft, firstRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 20f,
                segmentRight = 280f,
                isFirst = true,
                isLast = false,
                paddingStartPx = 12f,
                paddingEndPx = 12f,
                splitEdgePaddingPx = 0f,
            )
        assertEquals(8f, firstLeft)
        assertEquals(280f, firstRight)

        val (lastLeft, lastRight) =
            raftInlineBoxSegmentHorizontalBounds(
                segmentLeft = 0f,
                segmentRight = 100f,
                isFirst = false,
                isLast = true,
                paddingStartPx = 12f,
                paddingEndPx = 12f,
                splitEdgePaddingPx = 0f,
            )
        assertEquals(0f, lastLeft)
        assertEquals(112f, lastRight)
    }

    @Test
    fun unresolvedMultiCharInlinePlaceholderStaysUntouchedForFallback() {
        val mathId = raftInlineMathContentId("k = 64, d = 2")
        val annotated =
            buildAnnotatedString {
                append("参数 ")
                appendInlineContent(mathId, "k = 64, d = 2")
                append(" 后面")
            }
        val collapsed = annotated.withCollapsedSingleCharInlinePlaceholders(emptyMap())
        assertEquals(annotated, collapsed.text)
        assertTrue(collapsed.inlineContent.isEmpty())
    }

    @Test
    fun resolvedInlineMathCollapsesToSingleCharAndKeepsTrailingTaskChipBoxesMarksAndLinksAligned() {
        val mathSource = "k = 64, d = 2"
        val mathId = raftInlineMathContentId(mathSource)
        val inProgress = raftMarkdownTaskChipStyle(TaskStatus.InProgress)
        val done = raftMarkdownTaskChipStyle(TaskStatus.Done)

        val annotated =
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Medium)) {
                    append("先看 ")
                    appendInlineContent(mathId, mathSource)
                    append(" 我会统筹 Theorist（")
                    withRaftInlineChipGaps(inProgress.box) {
                        withLink(LinkAnnotation.Clickable(tag = "task:98", linkInteractionListener = {})) {
                            appendRaftMarkdownTaskChip(inProgress, "#zk-ideation:#98", spacerAsPlaceholder = false)
                        }
                    }
                    append("）与 ProverDev（")
                    withRaftInlineChipGaps(done.box) {
                        withLink(LinkAnnotation.Clickable(tag = "task:99", linkInteractionListener = {})) {
                            appendRaftMarkdownTaskChip(done, "#zk-ideation:#99", spacerAsPlaceholder = false)
                        }
                    }
                    append("）从两条主线")
                }
            }

        val inlineContent =
            mapOf(
                mathId to
                    InlineTextContent(
                        Placeholder(40.sp, 14.sp, PlaceholderVerticalAlign.AboveBaseline)
                    ) {},
            ) + raftInlineGapInlineContent(annotated.raftMarkdownInlineContentIds())

        val collapsed = annotated.withCollapsedSingleCharInlinePlaceholders(inlineContent)
        val shift = mathSource.length - 1
        assertEquals(annotated.length - shift, collapsed.text.length)

        // The math range itself collapsed to 1-char `\uFFFC`, and all resolved inline placeholders have length 1.
        val placeholderRanges =
            collapsed.text.getStringAnnotations(RaftInlineContentAnnotationTag, 0, collapsed.text.length)
        assertTrue(placeholderRanges.isNotEmpty())
        placeholderRanges.forEach { range ->
            assertEquals(1, range.end - range.start, "placeholder ${range.item} must span 1 char")
            assertEquals("\uFFFC", collapsed.text.text.substring(range.start, range.end))
            assertTrue(range.item in collapsed.inlineContent, "missing inlineContent for ${range.item}")
        }

        // Both task-ref chip boxes and status-dot marks align directly on their leading word joiner + glued label.
        val boxes = collapsed.text.raftInlineBoxRanges()
        val marks = collapsed.text.raftInlineMarkRanges()
        assertEquals(2, boxes.size)
        assertEquals(2, marks.size)
        assertEquals("\u2060${"#zk-ideation:#98".withRaftInlineChipGlue()}\u2060", collapsed.text.text.substring(boxes[0].start, boxes[0].end))
        assertEquals("\u2060${"#zk-ideation:#99".withRaftInlineChipGlue()}\u2060", collapsed.text.text.substring(boxes[1].start, boxes[1].end))
        assertEquals(boxes[0].start, marks[0].start)
        assertEquals(boxes[1].start, marks[1].start)

        // Link annotations after the math also match the exact collapsed chip ranges.
        val links = collapsed.text.getLinkAnnotations(0, collapsed.text.length)
        assertEquals(2, links.size)
        assertEquals(boxes[0].start, links[0].start)
        assertEquals(boxes[0].end, links[0].end)
        assertEquals(boxes[1].start, links[1].start)
        assertEquals(boxes[1].end, links[1].end)

        // Outer SpanStyle spanning across the math stays one unbroken span over the whole collapsed text.
        assertTrue(
            collapsed.text.spanStyles.any {
                it.item.fontWeight == FontWeight.Medium && it.start == 0 && it.end == collapsed.text.length
            }
        )
    }

    @Test
    fun duplicateInlineIdsWithDifferentAlternateTextGetDistinctWrappedEntries() {
        val imageId = "image_url"
        val annotated =
            buildAnnotatedString {
                append("A ")
                appendInlineContent(imageId, "https://example.com/one.png")
                append(" B ")
                appendInlineContent(imageId, "https://example.com/two.png")
                append(" C")
            }
        val inlineContent =
            mapOf(
                imageId to
                    InlineTextContent(
                        Placeholder(100.sp, 80.sp, PlaceholderVerticalAlign.AboveBaseline)
                    ) {},
            )
        val collapsed = annotated.withCollapsedSingleCharInlinePlaceholders(inlineContent)
        assertEquals("A \uFFFC B \uFFFC C", collapsed.text.text)
        val ranges = collapsed.text.getStringAnnotations(RaftInlineContentAnnotationTag, 0, collapsed.text.length)
        assertEquals(2, ranges.size)
        assertTrue(ranges[0].item != ranges[1].item, "distinct alternate texts must not collide on one id")
        assertTrue(ranges[0].item in collapsed.inlineContent)
        assertTrue(ranges[1].item in collapsed.inlineContent)
        assertTrue(imageId !in collapsed.inlineContent, "unreferenced original multi-char id should be dropped")
    }
}
