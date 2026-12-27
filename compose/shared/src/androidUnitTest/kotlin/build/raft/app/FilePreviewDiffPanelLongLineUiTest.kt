package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.files.RaftFilePreviewDiffHorizontalScrollTestTag
import build.raft.app.files.RaftFilePreviewDiffListTestTag
import build.raft.app.files.RaftFilePreviewDiffPanel
import build.raft.app.files.buildUnifiedDiffVisualLines
import build.raft.app.files.computeUnifiedDiffStats
import build.raft.designsystem.gesture.LocalRaftBackSwipeRegions
import build.raft.designsystem.gesture.RaftBackSwipeRegions
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Regression coverage for Hands iOS `40ae8a0c` (`#wg-mobile-feedback:#393` and 1.47.0 follow-up):
 * 1. Opening a `.patch` with a 61,637 B single ultra-long line at `1125x2436@3x` neither throws
 *    Compose's 18-bit `Constraints` exception nor inflates the canvas to `4,000.dp` — wrapped lines
 *    stay strictly within viewport width so the full tail marker is visible by vertical scroll.
 * 2. Mixed patches (wide normal code lines > 2 screens + 61,637 B ultra-long line) keep horizontal
 *    scrolling for normal code lines, keep wrapped long-line text anchored inside the visible
 *    viewport while horizontally scrolled > 1 screen, and cooperate with `rememberRaftBackSwipeScroll`
 *    so swiping right scrolls back to `x = 0` before releasing back-swipe to pop the page.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [34],
    qualifiers = "w375dp-h812dp-xxhdpi",
    shadows = [FilePreviewDiffPanelLongLineUiTest.NoSurfaceMagnifier::class],
)
class FilePreviewDiffPanelLongLineUiTest {
    /** Robolectric's Magnifier has no Surface and throws when dismissed on teardown. */
    @Implements(android.widget.Magnifier::class)
    class NoSurfaceMagnifier {
        @Implementation fun show(sourceCenterX: Float, sourceCenterY: Float) {}

        @Implementation fun show(sourceCenterX: Float, sourceCenterY: Float, magnifierCenterX: Float, magnifierCenterY: Float) {}

        @Implementation fun update() {}

        @Implementation fun dismiss() {}
    }

    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun buildSyntheticUltraLongPatch(
        charCount: Int,
        tailMarker: String,
    ): String {
        val body = "+" + "W".repeat(charCount) + tailMarker
        return buildString {
            appendLine("diff --git a/a.js b/a.js")
            appendLine("--- a/a.js")
            appendLine("+++ b/a.js")
            appendLine("@@ -1,1 +1,1 @@")
            appendLine("-old()")
            append(body)
        }
    }

    private fun assertFullyVisibleWithinViewport(
        node: SemanticsNode,
        viewportWidthPx: Int,
        label: String,
    ) {
        val unclippedLeft = node.positionInRoot.x
        val unclippedRight = unclippedLeft + node.size.width
        assertTrue(
            node.size.width > 0 &&
                node.boundsInRoot.width >= node.size.width.toFloat() - 1f &&
                node.boundsInRoot.height > 0f &&
                unclippedLeft >= 0f &&
                unclippedRight <= viewportWidthPx.toFloat(),
            "Expected $label unclipped inside [0..$viewportWidthPx], got left=$unclippedLeft right=$unclippedRight size=${node.size} boundsInRoot=${node.boundsInRoot}",
        )
    }

    @Test
    fun ultraLongSingleLinePatchExceeding262286PxWrapsWithinViewportAtIos3xAndKeepsFullTailVisible() =
        runRobolectricComposeUiTest {
            val tailMarker = "EOLMARK-XQ7291-END"
            val bodyLen = 61_637 - 1 - tailMarker.length
            val patch = buildSyntheticUltraLongPatch(charCount = bodyLen, tailMarker = tailMarker)
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)
            val regions = RaftBackSwipeRegions()
            var preFixContentWidthPx = 0

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val density = LocalDensity.current
                    SideEffect { regions.density = density.density }
                    val textMeasurer = rememberTextMeasurer()
                    val monoStyle = RaftTheme.typography.monoCode
                    val rawLongest = remember(patch) { patch.lineSequence().maxByOrNull { it.length }.orEmpty() }
                    preFixContentWidthPx =
                        remember(rawLongest, monoStyle, density, textMeasurer) {
                            val rawTextPx =
                                textMeasurer
                                    .measure(
                                        text = rawLongest,
                                        style = monoStyle.copy(fontWeight = FontWeight.SemiBold),
                                        softWrap = false,
                                        maxLines = 1,
                                    )
                                    .size
                                    .width
                            rawTextPx + with(density) { (RaftAppSpacing.Md * 2 + 16.dp).roundToPx() }
                        }
                    CompositionLocalProvider(
                        LocalActivity provides RaftPageActivity(pager),
                        LocalRaftBackSwipeRegions provides regions,
                    ) {
                        RaftFilePreviewDiffPanel(
                            stats = stats,
                            content = patch,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            waitForIdle()

            assertTrue(
                preFixContentWidthPx >= 262_286,
                "Expected pre-fix @3x content width >= 262286 px to reproduce 40ae8a0c, got $preFixContentWidthPx",
            )
            onNodeWithText("+1").assertExists()
            onNodeWithText("-1").assertExists()

            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            listNode.assertExists()
            val listWidthPx = listNode.fetchSemanticsNode().size.width
            assertEquals(
                1_125,
                listWidthPx,
                "Expected pure ultra-long patch to stay at viewport width (1125 px), got $listWidthPx",
            )
            // No horizontal overflow => native full-page back swipe is never blocked.
            val scrollBounds = onNodeWithTag(RaftFilePreviewDiffHorizontalScrollTestTag).fetchSemanticsNode().boundsInRoot
            assertFalse(
                regions.contentConsumesBackSwipeAtPoint(
                    (scrollBounds.center.x / 3f).toDouble(),
                    (scrollBounds.center.y / 3f).toDouble(),
                ),
            )

            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "pure ultra-long tail marker",
            )
        }

    @Test
    fun mixedWideCodeAndUltraLongLineKeepsWrappedTailVisibleWhileScrolledAndCooperatesWithBackSwipe() =
        runRobolectricComposeUiTest {
            val wideMarker = "WIDE_NORMAL_LINE_END"
            val wideNormalLine = "+val wideCode = \"" + "x".repeat(140) + "\" // $wideMarker"
            val tailMarker = "EOLMARK-XQ7291-END"
            val ultraLongLine = "+" + "a".repeat(61_637 - 1 - tailMarker.length) + tailMarker
            val patch =
                buildString {
                    appendLine("diff --git a/mixed.kt b/mixed.kt")
                    appendLine("--- a/mixed.kt")
                    appendLine("+++ b/mixed.kt")
                    appendLine("@@ -1,1 +1,2 @@")
                    appendLine("-old()")
                    appendLine(wideNormalLine)
                    append(ultraLongLine)
                }
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)
            val regions = RaftBackSwipeRegions()

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val density = LocalDensity.current
                    SideEffect { regions.density = density.density }
                    CompositionLocalProvider(
                        LocalActivity provides RaftPageActivity(pager),
                        LocalRaftBackSwipeRegions provides regions,
                    ) {
                        RaftFilePreviewDiffPanel(
                            stats = stats,
                            content = patch,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            waitForIdle()

            val hScrollNode = onNodeWithTag(RaftFilePreviewDiffHorizontalScrollTestTag)
            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            val listWidthPx = listNode.fetchSemanticsNode().size.width
            assertTrue(
                listWidthPx > 1_125 * 2,
                "Expected mixed patch normal code line to exceed 2 viewports (> 2250 px), got $listWidthPx",
            )
            assertTrue(
                listWidthPx < 4_000 * 3,
                "Expected ultra-long line not to inflate canvas to 4000dp (12000 px), got $listWidthPx",
            )

            val hBounds = hScrollNode.fetchSemanticsNode().boundsInRoot
            val probeXPt = (hBounds.center.x / 3f).toDouble()
            val probeYPt = (hBounds.center.y / 3f).toDouble()

            // 1. At x = 0: back-swipe yields so native interactive pop can start.
            assertFalse(regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt))

            // 2. Drag horizontally past one full viewport (> 1,125 px) on the wide normal line.
            repeat(3) {
                mainClock.advanceTimeBy(500L)
                hScrollNode.performTouchInput {
                    swipeLeft(
                        startX = width * 0.9f,
                        endX = width * 0.1f,
                        durationMillis = 120,
                    )
                }
                waitForIdle()
            }
            val wideAfterLeftSwipeNode = onNodeWithText(wideMarker, substring = true).fetchSemanticsNode()
            val wideAfterLeftSwipeX = wideAfterLeftSwipeNode.positionInRoot.x
            assertTrue(
                wideAfterLeftSwipeX < -1_125f,
                "Expected horizontal scroll > 1 full viewport (> 1125 px left), got wideLine.positionInRoot.x=$wideAfterLeftSwipeX, boundsInRoot=${wideAfterLeftSwipeNode.boundsInRoot}, consumesBackSwipe=${regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt)}",
            )
            assertTrue(
                regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt),
                "Expected back-swipe to be held by horizontalScroll while x > 0",
            )

            // 3. Scroll vertically down into the 61,637 B wrapped block: tail marker must remain
            // anchored inside the visible [0..1125] viewport (no blank background screen).
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "mixed wrapped tail while scrolled right",
            )
            assertTrue(
                regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt),
                "Expected right swipe on wrapped segment while x > 0 to scroll back instead of popping page",
            )

            // 4. Swipe right back to x = 0: back-swipe releases only once back at x = 0, and
            // the full tail marker remains visible throughout.
            var rightSwipesPerformed = 0
            repeat(6) {
                if (regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt)) {
                    rightSwipesPerformed++
                    mainClock.advanceTimeBy(500L)
                    hScrollNode.performTouchInput {
                        swipeRight(
                            startX = width * 0.1f,
                            endX = width * 0.9f,
                            durationMillis = 120,
                        )
                    }
                    waitForIdle()
                }
            }
            assertTrue(rightSwipesPerformed >= 1, "Expected at least one right swipe to return from x > 0")
            assertFalse(
                regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt),
                "Expected back-swipe to release to native pop once horizontalScroll returns to x = 0",
            )
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "mixed wrapped tail at x = 0",
            )
            // Scroll back to the wide normal code line and confirm horizontal scroll returned to x = 0.
            listNode.performScrollToIndex(0)
            waitForIdle()
            val wideAtOriginX = onNodeWithText(wideMarker, substring = true).fetchSemanticsNode().positionInRoot.x
            assertTrue(
                wideAtOriginX >= 0f,
                "Expected wide normal line back at origin x >= 0 after right swipe, got $wideAtOriginX",
            )
        }

    @Test
    fun mixedWideCodeAndUltraLongLineKeepsWrappedTailVisibleInRtlWhileScrolled() =
        runRobolectricComposeUiTest {
            val wideMarker = "RTL_WIDE_LINE_END"
            val wideNormalLine = "+val rtlWideCode = \"" + "x".repeat(140) + "\" // $wideMarker"
            val tailMarker = "RTL-EOLMARK-END"
            val ultraLongLine = "+" + "a".repeat(5_000) + tailMarker
            val patch =
                buildString {
                    appendLine("diff --git a/rtl.kt b/rtl.kt")
                    appendLine("@@ -1,1 +1,2 @@")
                    appendLine(wideNormalLine)
                    append(ultraLongLine)
                }
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)
            val regions = RaftBackSwipeRegions()

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val density = LocalDensity.current
                    SideEffect { regions.density = density.density }
                    CompositionLocalProvider(
                        LocalLayoutDirection provides LayoutDirection.Rtl,
                        LocalActivity provides RaftPageActivity(pager),
                        LocalRaftBackSwipeRegions provides regions,
                    ) {
                        RaftFilePreviewDiffPanel(
                            stats = stats,
                            content = patch,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            waitForIdle()

            val hScrollNode = onNodeWithTag(RaftFilePreviewDiffHorizontalScrollTestTag)
            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            val hBounds = hScrollNode.fetchSemanticsNode().boundsInRoot
            val probeXPt = (hBounds.center.x / 3f).toDouble()
            val probeYPt = (hBounds.center.y / 3f).toDouble()
            assertFalse(regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt))

            val wideInitialX = onNodeWithText(wideMarker, substring = true).fetchSemanticsNode().positionInRoot.x
            // In RTL, forward horizontal scroll moves content rightward (finger drags right).
            repeat(3) {
                mainClock.advanceTimeBy(500L)
                hScrollNode.performTouchInput {
                    swipeRight(
                        startX = width * 0.1f,
                        endX = width * 0.9f,
                        durationMillis = 120,
                    )
                }
                waitForIdle()
            }
            val wideScrolledX = onNodeWithText(wideMarker, substring = true).fetchSemanticsNode().positionInRoot.x
            assertTrue(
                wideScrolledX - wideInitialX > 1_125f,
                "Expected RTL horizontal scroll > 1125 px, initial=$wideInitialX scrolled=$wideScrolledX",
            )
            assertTrue(
                regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt),
                "Expected RTL back-swipe held while scrolled forward",
            )

            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "RTL wrapped tail while scrolled",
            )

            // In RTL, back-direction drag is leftward; returns scroll to x = 0 before releasing pop.
            var backSwipesPerformed = 0
            repeat(6) {
                if (regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt)) {
                    backSwipesPerformed++
                    mainClock.advanceTimeBy(500L)
                    hScrollNode.performTouchInput {
                        swipeLeft(
                            startX = width * 0.9f,
                            endX = width * 0.1f,
                            durationMillis = 120,
                        )
                    }
                    waitForIdle()
                }
            }
            assertTrue(backSwipesPerformed >= 1, "Expected at least one RTL back swipe to return to x = 0")
            assertFalse(
                regions.contentConsumesBackSwipeAtPoint(probeXPt, probeYPt),
                "Expected RTL back-swipe released once horizontalScroll returned to x = 0",
            )
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "RTL wrapped tail at x = 0",
            )
        }

    @Test
    fun unsplitOverflowLineBetweenCanvasCapAndSegmentLimitWrapsInsideViewport() =
        runRobolectricComposeUiTest {
            val tailMarker = "UNSPLIT_OVERFLOW_TAIL"
            // 700 chars is <= RaftDiffPreviewMaxSegmentChars (1,000) so it stays unsplit, yet
            // exceeds 4,000.dp on @3x — must be promoted to wrapToViewport instead of wrapping
            // across a 4,000.dp wide canvas.
            val patch = buildSyntheticUltraLongPatch(charCount = 700, tailMarker = tailMarker)
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        RaftFilePreviewDiffPanel(
                            stats = stats,
                            content = patch,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            waitForIdle()

            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            assertEquals(1_125, listNode.fetchSemanticsNode().size.width)
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "unsplit overflow line tail",
            )
        }

    @Test
    fun ultraLongSingleLinePatchRendersAtAndroidFractionalDensity() =
        runRobolectricComposeUiTest {
            val tailMarker = "TAIL_MARKER_40AE8A0C_ANDROID"
            val patch = buildSyntheticUltraLongPatch(charCount = 14_000, tailMarker = tailMarker)
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)
            val fractionalDensity = Density(density = 2.625f, fontScale = 1.2f)
            val expectedViewportPx = with(fractionalDensity) { 411.dp.roundToPx() }

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                CompositionLocalProvider(
                    LocalDensity provides fractionalDensity,
                    LocalActivity provides RaftPageActivity(pager),
                ) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        Box(modifier = Modifier.requiredSize(width = 411.dp, height = 891.dp)) {
                            RaftFilePreviewDiffPanel(
                                stats = stats,
                                content = patch,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            listNode.assertExists()
            assertEquals(expectedViewportPx, listNode.fetchSemanticsNode().size.width)
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = expectedViewportPx,
                label = "Android fractional-density tail",
            )
        }

    @Test
    fun ultraLongSingleLinePatchRendersInsideTallViewportCrossing18BitHeightBucket() =
        runRobolectricComposeUiTest {
            val tallOverflowMarker = "TALL_UNSPLIT_OVERFLOW_END"
            val tailMarker = "TAIL_MARKER_40AE8A0C_TALL"
            val patch =
                buildString {
                    appendLine("diff --git a/tall.js b/tall.js")
                    appendLine("@@ -1,1 +1,2 @@")
                    appendLine("+" + "m".repeat(400) + tallOverflowMarker)
                    append("+" + "W".repeat(14_000) + tailMarker)
                }
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        // 24,000 dp @3x = 72,000 px height (> 65,534 px 16-bit height ceiling),
                        // forcing Compose's shared width+height budget down to 8,190 px (< 12,000 px
                        // soft cap) during a live layout pass.
                        Box(modifier = Modifier.requiredSize(width = 375.dp, height = 24_000.dp)) {
                            RaftFilePreviewDiffPanel(
                                stats = stats,
                                content = patch,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            listNode.assertExists()
            val listWidthPx = listNode.fetchSemanticsNode().size.width
            // Both the 400-char unsplit line (> 8,190 px) and the 14,000-char split line wrap to
            // the 1,125 px viewport width rather than inflating the canvas.
            assertEquals(
                1_125,
                listWidthPx,
                "Expected tall-viewport unsplit overflow promotion to keep list width at 1125 px, got $listWidthPx",
            )
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tallOverflowMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "tall-viewport 400-char unsplit overflow line",
            )
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            assertFullyVisibleWithinViewport(
                node = onNodeWithText(tailMarker, substring = true).assertExists().fetchSemanticsNode(),
                viewportWidthPx = 1_125,
                label = "tall-viewport tail",
            )
        }
}
