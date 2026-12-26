package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.files.RaftDiffPreviewMaxCanvasWidthPx
import build.raft.app.files.RaftFilePreviewDiffListTestTag
import build.raft.app.files.RaftFilePreviewDiffPanel
import build.raft.app.files.buildUnifiedDiffVisualLines
import build.raft.app.files.computeUnifiedDiffStats
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression coverage for Hands iOS `40ae8a0c` (`#wg-mobile-feedback:#393`): opening a `.patch`
 * attachment with a single ultra-long line whose raw unwrapped width exceeds Compose's 18-bit
 * `Constraints` ceiling (`262,143 px`) previously threw `IllegalArgumentException` inside
 * `SizeNode.measure` on `1125x2436@3x`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w375dp-h812dp-xxhdpi")
class FilePreviewDiffPanelLongLineUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun buildSyntheticUltraLongPatch(
        charCount: Int,
        tailMarker: String,
    ): String {
        val body = "+" + "W".repeat(charCount) + tailMarker
        return buildString {
            appendLine("diff --git a/bundle.min.js b/bundle.min.js")
            appendLine("--- a/bundle.min.js")
            appendLine("+++ b/bundle.min.js")
            appendLine("@@ -1,1 +1,1 @@")
            appendLine("-old()")
            append(body)
        }
    }

    @Test
    fun ultraLongSingleLinePatchExceeding262286PxRendersAtIos3xAndKeepsTailAccessible() =
        runRobolectricComposeUiTest {
            val tailMarker = "TAIL_MARKER_40AE8A0C_IOS3X"
            // 14,000 monospace chars at @3x saturates TextMeasurer's 262,142 px width; adding
            // the diff row's 48.dp (144 px @3x) padding + buffer reproduces the exact 262,286 px
            // width that crashed SizeNode.measure in Hands 40ae8a0c.
            val patch = buildSyntheticUltraLongPatch(charCount = 14_000, tailMarker = tailMarker)
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)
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

            assertTrue(
                preFixContentWidthPx >= 262_286,
                "Expected pre-fix @3x content width >= 262286 px to reproduce 40ae8a0c, got $preFixContentWidthPx",
            )
            onNodeWithText("+1").assertExists()
            onNodeWithText("-1").assertExists()

            val listNode = onNodeWithTag(RaftFilePreviewDiffListTestTag)
            listNode.assertExists()
            val listWidthPx = listNode.fetchSemanticsNode().size.width
            assertTrue(listWidthPx > 1_125, "Expected horizontal scroll wider than 1125px viewport, got $listWidthPx")
            assertTrue(
                listWidthPx <= RaftDiffPreviewMaxCanvasWidthPx,
                "Expected list width <= $RaftDiffPreviewMaxCanvasWidthPx px, got $listWidthPx",
            )

            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            onNodeWithText(tailMarker, substring = true).assertExists()
        }

    @Test
    fun ultraLongSingleLinePatchRendersAtAndroidFractionalDensity() =
        runRobolectricComposeUiTest {
            val tailMarker = "TAIL_MARKER_40AE8A0C_ANDROID"
            val patch = buildSyntheticUltraLongPatch(charCount = 14_000, tailMarker = tailMarker)
            val stats = computeUnifiedDiffStats(patch)
            val visualLines = buildUnifiedDiffVisualLines(patch)

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 2.625f, fontScale = 1.2f),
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
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            onNodeWithText(tailMarker, substring = true).assertExists()
        }

    @Test
    fun ultraLongSingleLinePatchRendersInsideTallViewportCrossing18BitHeightBucket() =
        runRobolectricComposeUiTest {
            val tailMarker = "TAIL_MARKER_40AE8A0C_TALL"
            val patch = buildSyntheticUltraLongPatch(charCount = 14_000, tailMarker = tailMarker)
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
            assertTrue(
                listWidthPx <= 8_190,
                "Expected shared Constraints ceiling <= 8190 px at 72,000 px height, got $listWidthPx",
            )
            listNode.performScrollToIndex(visualLines.lastIndex)
            waitForIdle()
            onNodeWithText(tailMarker, substring = true).assertExists()
        }
}
