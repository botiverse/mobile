package build.raft.app.files

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftNetworkClient
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftAttachmentDiffPreviewTest {
    private class ScriptedDiffNetworkClient(
        private val responses: ArrayDeque<HomeNetworkResponse>,
        private val firstGate: CompletableDeferred<Unit>? = null,
        private val onFirstStarted: CompletableDeferred<Unit>? = null,
    ) : RaftNetworkClient {
        val paths = mutableListOf<String>()
        val queries = mutableListOf<List<Pair<String, String>>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            val idx = paths.size
            paths += path
            queries += query
            if (idx == 0 && firstGate != null) {
                onFirstStarted?.complete(Unit)
                firstGate.await()
            }
            return responses.removeFirst()
        }
    }

    @Test
    fun detectsDiffAndPatchAttachmentsByExtensionOrMime() {
        assertTrue(isDiffPatchAttachment("changes.diff", null))
        assertTrue(isDiffPatchAttachment("fix.PATCH", "text/plain"))
        assertTrue(isDiffPatchAttachment("untitled", "text/x-diff; charset=utf-8"))
        assertTrue(isDiffPatchAttachment("untitled", "application/x-patch"))
        assertFalse(isDiffPatchAttachment("notes.md", "text/markdown"))
        assertFalse(isDiffPatchAttachment("diff.txt", "text/plain"))
    }

    @Test
    fun computesUnifiedDiffStatsAcrossGitIndexHunkOnlyAndCrlfDiffs() {
        val sample =
            "diff --git a/my file.kt b/my file.kt\r\n" +
                "--- a/my file.kt\r\n" +
                "+++ b/my file.kt\r\n" +
                "@@ -1,2 +1,3 @@\r\n" +
                " keep\r\n" +
                "-old\r\n" +
                "+new1\r\n" +
                "+new2\r\n" +
                "Index: b.kt\r\n" +
                "--- b.kt\r\n" +
                "+++ /dev/null\r\n" +
                "@@ -10,1 +0,0 @@\r\n" +
                "-gone\r\n"
        val stats = computeUnifiedDiffStats(sample)
        assertEquals(AttachmentPreviewContent.Diff(files = 2, hunks = 2, additions = 2, deletions = 2), stats)

        val hunkOnly = "@@ -1,1 +1,2 @@\n-old\n+new\n+more\n"
        assertEquals(AttachmentPreviewContent.Diff(files = 1, hunks = 1, additions = 2, deletions = 1), computeUnifiedDiffStats(hunkOnly))

        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("diff --git a/a.kt b/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("Index: b.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("+++ b/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, classifyUnifiedDiffLine("--- a/a.kt"))
        assertEquals(RaftUnifiedDiffLineKind.HunkHeader, classifyUnifiedDiffLine("@@ -1,2 +1,3 @@"))
        assertEquals(RaftUnifiedDiffLineKind.Addition, classifyUnifiedDiffLine("+added"))
        assertEquals(RaftUnifiedDiffLineKind.Deletion, classifyUnifiedDiffLine("-removed"))
        assertEquals(RaftUnifiedDiffLineKind.Context, classifyUnifiedDiffLine(" unchanged"))
    }

    @Test
    fun summaryHostCachesTerminalAnswersPeeksSynchronouslyAndDoesNotPinUnavailable() = runBlocking {
        val network =
            ScriptedDiffNetworkClient(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(code = 200, bodyText = """{"status":"unsupported","reason":"unavailable"}"""),
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":3,"hunks":5,"additions":42,"deletions":7}}}""",
                        ),
                    )
                )
            )
        val host = RaftThreadAttachmentDiffSummaryHost(network)

        assertNull(host.peekCached("att-1"))
        assertNull(host.loadDiffStats("att-1"))
        assertNull(host.peekCached("att-1"))

        val loaded = host.loadDiffStats("att-1")
        val expected = AttachmentPreviewContent.Diff(files = 3, hunks = 5, additions = 42, deletions = 7)
        assertEquals(expected, loaded)
        assertEquals(RaftDiffSummaryLookup.Stats(expected), host.peekCached("att-1"))
        // Third call hits cache (no extra network call)
        assertEquals(expected, host.loadDiffStats("att-1"))
        assertEquals(2, network.paths.size)
        assertEquals("attachments/att-1/preview", network.paths.first())
        assertEquals(listOf("view" to "summary"), network.queries.first())
    }

    @Test
    fun ownerCancellationAllowsActiveWaiterToRecoverAndFetch() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val network =
            ScriptedDiffNetworkClient(
                responses =
                    ArrayDeque(
                        listOf(
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":1,"hunks":1,"additions":4,"deletions":2}}}""",
                            ),
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"status":"ok","data":{"kind":"diff","stats":{"files":1,"hunks":1,"additions":4,"deletions":2}}}""",
                            ),
                        )
                    ),
                firstGate = gate,
                onFirstStarted = started,
            )
        val host = RaftThreadAttachmentDiffSummaryHost(network)

        val owner = async { host.loadDiffStats("att-cancel") }
        started.await()
        val waiter = async { host.loadDiffStats("att-cancel") }
        yield()
        yield()
        owner.cancel()
        val recovered = waiter.await()
        assertEquals(AttachmentPreviewContent.Diff(files = 1, hunks = 1, additions = 4, deletions = 2), recovered)
        assertEquals(2, network.paths.size)
    }

    @Test
    fun maxRepresentableConstraintsWidthMatchesComposeBitBucketsExactly() {
        val boundaryHeights =
            listOf(
                0 to 262_142,
                2_436 to 262_142,
                8_190 to 262_142,
                8_191 to 65_534,
                32_766 to 65_534,
                32_767 to 32_766,
                65_534 to 32_766,
                65_535 to 8_190,
                262_142 to 8_190,
            )
        for ((heightPx, expectedMaxWidthPx) in boundaryHeights) {
            val incoming = Constraints(minWidth = 0, maxWidth = 1_125, minHeight = 0, maxHeight = heightPx)
            val computed = maxRepresentableConstraintsWidthPx(incoming)
            assertEquals(expectedMaxWidthPx, computed, "height=$heightPx")
            // Exact limit must construct valid Constraints with this height.
            val valid = Constraints(minWidth = computed, maxWidth = computed, minHeight = heightPx, maxHeight = heightPx)
            assertEquals(computed, valid.maxWidth)
            assertEquals(heightPx, valid.maxHeight)
            // +1 px crosses the shared bit / Infinity boundary and must be rejected by Compose.
            assertFailsWith<IllegalArgumentException>("height=$heightPx width=${computed + 1}") {
                Constraints(minWidth = computed + 1, maxWidth = computed + 1, minHeight = heightPx, maxHeight = heightPx)
            }
        }

        // Unbounded maxHeight uses minHeight for Compose's height bit bucket.
        assertEquals(262_142, maxRepresentableConstraintsWidthPx(Constraints(minHeight = 0, maxHeight = Constraints.Infinity)))
        assertEquals(65_534, maxRepresentableConstraintsWidthPx(Constraints(minHeight = 8_191, maxHeight = Constraints.Infinity)))
        assertEquals(8_190, maxRepresentableConstraintsWidthPx(Constraints(minHeight = 70_000, maxHeight = Constraints.Infinity)))
    }

    @Test
    fun safePxToDpWithinLimitNeverRoundsPastConstraintsBoundary() {
        val densities = listOf(1f, 1.5f, 2f, 2.625f, 2.75f, 3f, 3.5f, 4f)
        val limits = listOf(8_190, 32_766, 65_534, 262_142)
        for (scale in densities) {
            val density = Density(scale)
            for (limit in limits) {
                val dp = safePxToDpWithinLimit(px = limit + 500, maxPx = limit, density = density)
                val roundTrippedPx = with(density) { dp.roundToPx() }
                assertTrue(
                    roundTrippedPx in (limit - 1)..limit,
                    "density=$scale limit=$limit roundTrippedPx=$roundTrippedPx",
                )
            }
        }
    }

    @Test
    fun resolveSafeDiffContentWidthClampsHands40ae8a0cAndTallViewports() {
        // Exact iPhone13,1 @3x viewport (1125x2436) with 262,286 px raw measured line width.
        val ios3x = Density(3f)
        val iphoneConstraints = Constraints(minWidth = 1_125, maxWidth = 1_125, minHeight = 0, maxHeight = 2_436)
        val clampedIos =
            resolveSafeDiffContentWidthDp(
                constraints = iphoneConstraints,
                measuredLongestWidthPx = 262_286,
                density = ios3x,
            )
        val clampedIosPx = with(ios3x) { clampedIos.roundToPx() }
        assertTrue(clampedIosPx in 1_125..RaftDiffPreviewMaxCanvasWidthPx)
        Constraints(minWidth = clampedIosPx, maxWidth = clampedIosPx, minHeight = 2_436, maxHeight = 2_436)

        // Tall viewport in the 18-bit height bucket (70,000 px) drops max valid width to 8,190 px,
        // below the 16,384 px soft canvas cap — shared width+height bit limit must win.
        val tallConstraints = Constraints(minWidth = 1_125, maxWidth = 1_125, minHeight = 0, maxHeight = 70_000)
        val clampedTall =
            resolveSafeDiffContentWidthDp(
                constraints = tallConstraints,
                measuredLongestWidthPx = 262_286,
                density = ios3x,
            )
        val clampedTallPx = with(ios3x) { clampedTall.roundToPx() }
        assertTrue(clampedTallPx <= 8_190, "clampedTallPx=$clampedTallPx")
        Constraints(minWidth = clampedTallPx, maxWidth = clampedTallPx, minHeight = 70_000, maxHeight = 70_000)

        // Even if a caller raises soft canvas caps above 262,143, hard Constraints ceiling holds.
        val nearHardCap =
            resolveSafeDiffContentWidthDp(
                constraints = iphoneConstraints,
                measuredLongestWidthPx = 300_000,
                density = ios3x,
                maxCanvasWidthDp = 200_000.dp,
                maxCanvasWidthPx = 300_000,
            )
        val nearHardCapPx = with(ios3x) { nearHardCap.roundToPx() }
        assertTrue(nearHardCapPx <= 262_142, "nearHardCapPx=$nearHardCapPx")
        Constraints(minWidth = nearHardCapPx, maxWidth = nearHardCapPx, minHeight = 2_436, maxHeight = 2_436)

        // Normal lines keep exact desired width above viewport without unnecessary clamping.
        val normalWidth =
            resolveSafeDiffContentWidthDp(
                constraints = iphoneConstraints,
                measuredLongestWidthPx = 2_400,
                density = ios3x,
            )
        assertEquals(2_400, with(ios3x) { normalWidth.roundToPx() })

        // Wide viewport exceeding soft canvas cap preserves viewport width while staying within Constraints.
        val wideViewportConstraints = Constraints(minWidth = 20_000, maxWidth = 20_000, minHeight = 0, maxHeight = 2_436)
        val wideViewportWidth =
            resolveSafeDiffContentWidthDp(
                constraints = wideViewportConstraints,
                measuredLongestWidthPx = 5_000,
                density = ios3x,
            )
        assertEquals(20_000, with(ios3x) { wideViewportWidth.roundToPx() })

        // Unbounded width Constraints + negative or Int.MAX_VALUE measured width stay within soft & hard caps.
        val unboundedWidth = Constraints(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = 2_436)
        assertEquals(
            0,
            with(ios3x) {
                resolveSafeDiffContentWidthDp(unboundedWidth, measuredLongestWidthPx = -100, density = ios3x).roundToPx()
            },
        )
        val maxIntMeasured =
            with(ios3x) {
                resolveSafeDiffContentWidthDp(unboundedWidth, measuredLongestWidthPx = Int.MAX_VALUE, density = ios3x).roundToPx()
            }
        assertTrue(maxIntMeasured in 1..RaftDiffPreviewMaxCanvasWidthPx, "maxIntMeasured=$maxIntMeasured")
    }

    @Test
    fun buildUnifiedDiffVisualLinesSplitsLongLinesPreservingKindTailAndSurrogatePairs() {
        val tail = "TAIL_END_MARKER"
        val longAddedLine = "+" + "a".repeat(2_450) + "\uD83D\uDE00" + "b".repeat(500) + tail
        val diff = "diff --git a/app.js b/app.js\r\n@@ -1,1 +1,1 @@\r\n-old\r\n$longAddedLine\r\n"

        val visualLines = buildUnifiedDiffVisualLines(diff, maxSegmentChars = 1_000)
        assertEquals(RaftUnifiedDiffLineKind.FileHeader, visualLines[0].kind)
        assertEquals(RaftUnifiedDiffLineKind.HunkHeader, visualLines[1].kind)
        assertEquals(RaftUnifiedDiffLineKind.Deletion, visualLines[2].kind)

        val addedSegments = visualLines.drop(3).dropLast(1) // trailing newline yields final empty Context row
        assertEquals(3, addedSegments.size)
        assertTrue(addedSegments.all { it.kind == RaftUnifiedDiffLineKind.Addition })
        assertTrue(addedSegments.all { it.isSplitLongLine })
        assertTrue(visualLines.take(3).none { it.isSplitLongLine })
        assertTrue(addedSegments.all { it.text.length <= 1_000 })
        assertEquals(longAddedLine, addedSegments.joinToString("") { it.text })
        assertTrue(addedSegments.last().text.endsWith(tail))

        // Verify a surrogate pair right across the segment boundary is never torn in half.
        val boundaryLine = "+" + "x".repeat(998) + "\uD83D\uDE80" + "z"
        val splitBoundary = buildUnifiedDiffVisualLines(boundaryLine, maxSegmentChars = 1_000)
        assertEquals(2, splitBoundary.size)
        assertFalse(splitBoundary[0].text.last().isHighSurrogate())
        assertFalse(splitBoundary[1].text.first().isLowSurrogate())
        assertEquals(boundaryLine, splitBoundary.joinToString("") { it.text })

        // Empty content and degenerate segment limits (< 2) terminate cleanly without data loss.
        assertEquals(listOf(RaftUnifiedDiffVisualLine("", RaftUnifiedDiffLineKind.Context)), buildUnifiedDiffVisualLines(""))
        val tinyLimit = buildUnifiedDiffVisualLines("+a\uD83D\uDE80b", maxSegmentChars = 1)
        assertEquals("+a\uD83D\uDE80b", tinyLimit.joinToString("") { it.text })
        assertTrue(tinyLimit.all { it.kind == RaftUnifiedDiffLineKind.Addition })
    }

    @Test
    fun estimateDiffVisualColumnsWeightsTabsCjkAndEmojiAboveAscii() {
        assertTrue(estimateDiffVisualColumns("\t\t") > estimateDiffVisualColumns("ab"))
        assertTrue(estimateDiffVisualColumns("中文测试") > estimateDiffVisualColumns("abcd"))
        assertEquals(2, estimateDiffVisualColumns("\uD83D\uDE00"))
        assertEquals(0, estimateDiffVisualColumns("\u200B\uFEFF"))
        assertEquals(2, estimateDiffVisualColumns("“”"))
    }

    @Test
    fun resolveDiffWidthPlanKeepsPureUltraLongPatchAtViewportAndPromotesUnsplitOverflow() {
        val ios3x = Density(3f)
        val iphoneConstraints = Constraints(minWidth = 1_125, maxWidth = 1_125, minHeight = 0, maxHeight = 2_436)
        val charPx = 24
        val paddingPx = 144

        // 1. Pure ultra-long line patch (like Hands 40ae8a0c): split segments never inflate contentWidth.
        val pureLongPatch = "diff --git a/a.js b/a.js\n@@ -1,1 +1,1 @@\n+" + "a".repeat(61_637)
        val pureLines = buildUnifiedDiffVisualLines(pureLongPatch)
        val purePlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = pureLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(pureLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = { it.length * charPx + paddingPx },
            )
        assertEquals(1_125, purePlan.viewportWidthPx)
        assertEquals(1_125, purePlan.contentWidthPx)
        assertFalse(purePlan.canScrollHorizontally)
        assertEquals(0, purePlan.maxHorizontalOffsetPx)
        assertTrue(purePlan.overflowWrappedIndices.isEmpty())

        // 2. Mixed patch: 160-char normal code line + 700-char unsplit overflow (> 4000dp = 12000px @3x) + 61KB split line.
        val wideNormalLine = "+" + "w".repeat(160) // 161 * 24 + 144 = 4,008 px (> 2x 1,125, <= 12,000)
        val unsplitOverflowLine = "+" + "o".repeat(700) // 701 * 24 + 144 = 16,968 px (> 12,000)
        val splitLongLine = "+" + "a".repeat(5_000)
        val mixedPatch = "diff --git a/mix.js b/mix.js\n$wideNormalLine\n$unsplitOverflowLine\n$splitLongLine"
        val mixedLines = buildUnifiedDiffVisualLines(mixedPatch)
        val mixedPlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = mixedLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(mixedLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = { it.length * charPx + paddingPx },
            )
        assertEquals(1_125, mixedPlan.viewportWidthPx)
        assertEquals(161 * charPx + paddingPx, mixedPlan.contentWidthPx)
        assertTrue(mixedPlan.canScrollHorizontally)
        assertEquals(setOf(2), mixedPlan.overflowWrappedIndices)
        assertEquals(mixedPlan.contentWidthPx - 1_125, mixedPlan.maxHorizontalOffsetPx)

        // 3. Tall viewport crossing 18-bit height bucket (70,000 px -> 8,190 px max width) promotes 400-char unsplit line.
        val tallConstraints = Constraints(minWidth = 1_125, maxWidth = 1_125, minHeight = 0, maxHeight = 70_000)
        val line400 = "+" + "t".repeat(400) // 401 * 24 + 144 = 9,768 px (> 8,190)
        val tallLines = buildUnifiedDiffVisualLines("@@ -1 +1 @@\n$line400")
        val tallPlan =
            resolveDiffWidthPlan(
                constraints = tallConstraints,
                density = ios3x,
                visualLines = tallLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(tallLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = { it.length * charPx + paddingPx },
            )
        assertEquals(setOf(1), tallPlan.overflowWrappedIndices)
        assertEquals(1_125, tallPlan.contentWidthPx)
        assertTrue(tallPlan.contentWidthPx <= 8_190)
    }

    @Test
    fun resolveDiffWidthPlanNeverPrunesLongerAsciiPastTabCjkOrBmpEmojiLinesAndFastPathsAsciiOverflow() {
        val ios3x = Density(3f)
        val iphoneConstraints = Constraints(minWidth = 1_125, maxWidth = 1_125, minHeight = 0, maxHeight = 2_436)
        val charPx = 24
        val paddingPx = 144

        // 1. Tab-indented lines (rendered narrow like Android StaticLayout / SkParagraph) ahead of
        //    a longer 105-char ASCII code line must not prune the ASCII line.
        val tabbedLine = "+" + "\t".repeat(12) + "x".repeat(60)
        val longAsciiLine = "+" + "a".repeat(105)
        val tabDiff = listOf(tabbedLine, tabbedLine, tabbedLine, tabbedLine, longAsciiLine).joinToString("\n")
        val tabLines = buildUnifiedDiffVisualLines(tabDiff)
        val tabPlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = tabLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(tabLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                // Simulate 1-space tab width (narrower than 8-space upper bound).
                measureRowWidthPx = { it.length * charPx + paddingPx },
            )
        assertEquals(106 * charPx + paddingPx, tabPlan.contentWidthPx)
        assertTrue(tabPlan.canScrollHorizontally)

        // 2. CJK-heavy lines (~1.67x mono width) ahead of a longer 155-char ASCII code line must
        //    not prune the 155-char line.
        val cjkLine = "+" + "中".repeat(80)
        val ascii155 = "+" + "c".repeat(155)
        val cjkDiff = listOf(cjkLine, cjkLine, cjkLine, cjkLine, ascii155).joinToString("\n")
        val cjkLines = buildUnifiedDiffVisualLines(cjkDiff)
        val cjkPlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = cjkLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(cjkLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = { line ->
                    val widthPx =
                        line.sumOf { ch ->
                            if (ch in '\u0020'..'\u007E') charPx else 40 // 40 px ≈ 1.67x of 24 px
                        }
                    widthPx + paddingPx
                },
            )
        assertEquals(156 * charPx + paddingPx, cjkPlan.contentWidthPx)

        // 3. BMP emoji line (✅ U+2705 at ~2.3x mono width = 55 px) exceeding 12,000 px cap even
        //    when preceded by 4 fitting ASCII lines must still be measured and promoted to wrap.
        val bmpEmojiOverflow = "+" + "\u2705".repeat(230) // 230 * 55 + 24 + 144 = 12,818 > 12,000
        val ascii180 = "+" + "b".repeat(180) // 181 * 24 + 144 = 4,488
        val emojiDiff = listOf(ascii180, ascii180, ascii180, ascii180, bmpEmojiOverflow).joinToString("\n")
        val emojiLines = buildUnifiedDiffVisualLines(emojiDiff)
        val emojiPlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = emojiLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(emojiLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = { line ->
                    val widthPx = line.sumOf { ch -> if (ch == '\u2705') 55 else charPx }
                    widthPx + paddingPx
                },
            )
        assertEquals(setOf(4), emojiPlan.overflowWrappedIndices)
        assertEquals(181 * charPx + paddingPx, emojiPlan.contentWidthPx)

        // 4. Hundreds of unsplit 700-char ASCII lines (lower bound > 12,000 px) are promoted without
        //    invoking synchronous measureRowWidthPx.
        val manyOverflowLines = buildUnifiedDiffVisualLines((1..200).joinToString("\n") { "+" + "z".repeat(700) })
        var measureCalls = 0
        val fastPathPlan =
            resolveDiffWidthPlan(
                constraints = iphoneConstraints,
                density = ios3x,
                visualLines = manyOverflowLines,
                unsplitMetricsSortedDesc = buildUnsplitLineMetricsSortedDesc(manyOverflowLines),
                maxAsciiCharWidthPx = charPx.toFloat(),
                paddingAndBufferPx = paddingPx,
                measureRowWidthPx = {
                    measureCalls++
                    it.length * charPx + paddingPx
                },
            )
        assertEquals(0, measureCalls, "Expected ASCII lower-bound fast-path to avoid measuring obvious overflow lines")
        assertEquals(200, fastPathPlan.overflowWrappedIndices.size)
        assertEquals(1_125, fastPathPlan.contentWidthPx)
    }
}
