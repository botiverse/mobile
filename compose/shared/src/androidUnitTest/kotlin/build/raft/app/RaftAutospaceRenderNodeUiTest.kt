package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftAppTextAutospace
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.markdown.LocalRaftMarkdownFindQuery
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.thread.RAFT_LONG_MESSAGE_TOGGLE_TAG
import build.raft.app.thread.RaftLongMessageCollapseController
import build.raft.app.thread.RaftLongMessageCollapsibleBody
import build.raft.app.thread.raftLongMessageCollapseViewport
import build.raft.designsystem.text.LocalRaftTextAutospace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#625 PR #2: verifies Android-only lightweight `Modifier.graphicsLayer()`
 * (`CompositingStrategy.Auto`, `clip = false`) sub-RenderNode isolation on autospaced markdown
 * bodies, modifier stability across forced recompositions, ordering relative to inline decorations,
 * and invariance under selection, find highlights, links, and long-message auto-fold.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RaftAutospaceRenderNodeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Composable
    private fun MarkdownHost(
        autospaceOn: Boolean,
        findQuery: String? = null,
        content: @Composable () -> Unit,
    ) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalRaftTextAutospace provides if (autospaceOn) RaftAppTextAutospace else null,
            LocalRaftMarkdownFindQuery provides findQuery,
        ) {
            RaftDesignSystemTheme {
                Box(Modifier.width(360.dp)) {
                    content()
                }
            }
        }
    }

    @Test
    fun graphicsLayerAttachesOnlyToAutospacedBodiesWithAutoStrategyAndAfterDecorations() =
        runRobolectricComposeUiTest {
            val mixedDecorated = "请查看 `code` 与 [Raft](https://raft.build) 的1.42.0版本说明"
            val pureLatin = "Plain English paragraph with no CJK boundaries at all."
            val pureCjk = "纯中文段落不包含任何拉丁字母或数字"
            var autospaceOn by mutableStateOf(true)
            setContent {
                MarkdownHost(autospaceOn = autospaceOn) {
                    Column(Modifier.fillMaxWidth()) {
                        RaftMarkdownBody(body = mixedDecorated, isTagValid = { false })
                        RaftMarkdownBody(body = pureLatin, isTagValid = { false })
                        RaftMarkdownBody(body = pureCjk, isTagValid = { false })
                    }
                }
            }
            waitForIdle()

            val mixedModifiers =
                onNodeWithText("版本说明", substring = true)
                    .fetchSemanticsNode()
                    .layoutInfo
                    .getModifierInfo()
                    .map { it.modifier }
            val graphicsLayers = mixedModifiers.filter { it.javaClass.simpleName == "GraphicsLayerElement" }
            assertEquals(1, graphicsLayers.size, "mixed CJK/Latin body with autospace ON must attach one GraphicsLayerElement")
            assertEquals(
                Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Auto, clip = false),
                graphicsLayers.single(),
                "must use default CompositingStrategy.Auto and clip = false (never Offscreen)",
            )
            // Inline decorations (`DrawBehindElement`) must stay OUTER to `GraphicsLayerElement` so
            // post-layout decoration updates invalidate only outer drawBehind, not the text RenderNode.
            val drawBehindIdx = mixedModifiers.indexOfFirst { it.javaClass.simpleName == "DrawBehindElement" }
            val graphicsLayerIdx = mixedModifiers.indexOfFirst { it.javaClass.simpleName == "GraphicsLayerElement" }
            assertTrue(
                drawBehindIdx in 0 until graphicsLayerIdx,
                "DrawBehindElement ($drawBehindIdx) must precede GraphicsLayerElement ($graphicsLayerIdx)",
            )

            // Pure Latin and pure CJK bodies have zero autospace spans -> no extra GraphicsLayerElement.
            val pureLatinLayers =
                onNodeWithText(pureLatin)
                    .fetchSemanticsNode()
                    .layoutInfo
                    .getModifierInfo()
                    .count { it.modifier.javaClass.simpleName == "GraphicsLayerElement" }
            val pureCjkLayers =
                onNodeWithText(pureCjk)
                    .fetchSemanticsNode()
                    .layoutInfo
                    .getModifierInfo()
                    .count { it.modifier.javaClass.simpleName == "GraphicsLayerElement" }
            assertEquals(0, pureLatinLayers, "pure Latin must not allocate a text RenderNode")
            assertEquals(0, pureCjkLayers, "pure CJK must not allocate a text RenderNode")

            // Turning autospace OFF removes the text GraphicsLayerElement from mixed body as well.
            runOnIdle { autospaceOn = false }
            waitForIdle()
            val mixedLayersOff =
                onNodeWithText("版本说明", substring = true)
                    .fetchSemanticsNode()
                    .layoutInfo
                    .getModifierInfo()
                    .count { it.modifier.javaClass.simpleName == "GraphicsLayerElement" }
            assertEquals(0, mixedLayersOff, "autospace OFF must not attach GraphicsLayerElement")
        }

    @Test
    fun forcedRecompositionKeepsTextModifiersStableAndPreservesFindAndLinkClick() =
        runRobolectricComposeUiTest {
            var parentTick by mutableIntStateOf(0)
            var findQuery by mutableStateOf<String?>(null)
            val openedUrls = mutableListOf<String>()
            val body = "请打开 [Raft文档](https://raft.build/docs) 查看1.42.0与`inline`说明"
            setContent {
                val tick = parentTick
                MarkdownHost(autospaceOn = true, findQuery = findQuery) {
                    SelectionContainer {
                        // Capturing `tick` inside `onOpenUrl` forces `RaftMarkdownBody` to re-execute
                        // on each tick under Strong Skipping; updating `findQuery` to a non-matching
                        // token also forces `RaftMarkdownTextProvider.RichText` itself to re-execute.
                        RaftMarkdownBody(
                            body = body,
                            onOpenUrl = { if (tick >= 0) openedUrls += it },
                            isTagValid = { false },
                        )
                    }
                }
            }
            waitForIdle()

            val textNode = onNodeWithText("查看1.42.0", substring = true)
            val beforeModifiers = textNode.fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
            val beforeLayer = beforeModifiers.single { it.javaClass.simpleName == "GraphicsLayerElement" }
            val beforeDrawBehind = beforeModifiers.first { it.javaClass.simpleName == "DrawBehindElement" }

            // Force both RaftMarkdownBody (via tick-capturing callback) and RichText (via non-matching findQuery)
            // to recompose while layoutText & inlineDecorations stay unchanged.
            runOnIdle {
                parentTick = 1
                findQuery = "___nomatch___"
            }
            waitForIdle()
            runOnIdle { parentTick = 2 }
            waitForIdle()

            val afterModifiers = textNode.fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
            val afterLayer = afterModifiers.single { it.javaClass.simpleName == "GraphicsLayerElement" }
            val afterDrawBehind = afterModifiers.first { it.javaClass.simpleName == "DrawBehindElement" }
            assertSame(beforeLayer, afterLayer, "GraphicsLayerElement must stay identity-stable across forced recompositions")
            assertSame(beforeDrawBehind, afterDrawBehind, "inline decoration modifier must stay identity-stable across forced recompositions")

            // Matching find-in-thread query highlights cleanly with RenderNode active.
            runOnIdle { findQuery = "1.42.0" }
            waitForIdle()
            textNode.assertIsDisplayed()

            // Click exact link glyph center (avoiding whitespace outside TextLinkScope bounds on fillWidth = true).
            runOnIdle { findQuery = null }
            waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            textNode.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val linkCharIndex = layout.layoutInput.text.text.indexOf("Raft文档") + 2
            val linkCenter = layout.getBoundingBox(linkCharIndex).center
            textNode.performTouchInput { click(linkCenter) }
            waitForIdle()
            assertEquals(listOf("https://raft.build/docs"), openedUrls)
        }

    @Test
    fun longMessageAutoFoldAndAutospaceRenderNodeComposeAndExpandCleanly() =
        runRobolectricComposeUiTest {
            val longMixedBody =
                (1..45).joinToString("\n\n") { idx ->
                    "第${idx}段中英文混排测试Alpha${idx}与Beta${idx}验证LongMessage折叠与RenderNode兼容。"
                }
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)
            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftTextAutospace provides RaftAppTextAutospace,
                ) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                            LazyColumn(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .onPlaced { controller.onViewportPlaced(it) }
                                        .raftLongMessageCollapseViewport(
                                            controller = controller,
                                            verticalContentPaddingPx = 0,
                                            autoFoldEnabled = true,
                                            compactMode = false,
                                        ),
                            ) {
                                item(key = "m-long-autospace") {
                                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                        RaftLongMessageCollapsibleBody(
                                            controller = controller,
                                            messageId = "m-long-autospace",
                                            contentKey = "m-long-autospace:v1",
                                            alignEnd = false,
                                            onToggle = {
                                                controller.setExpanded(
                                                    "m-long-autospace",
                                                    !controller.isExpanded("m-long-autospace"),
                                                )
                                            },
                                        ) {
                                            RaftMarkdownBody(body = longMixedBody, isTagValid = { false })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()

            val firstParagraphLayers =
                onNodeWithText("第1段中英文混排测试", substring = true)
                    .fetchSemanticsNode()
                    .layoutInfo
                    .getModifierInfo()
                    .count { it.modifier.javaClass.simpleName == "GraphicsLayerElement" }
            assertEquals(1, firstParagraphLayers, "visible folded autospaced paragraph must carry its RenderNode layer")

            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertIsDisplayed().performClick()
            waitForIdle()
            assertTrue(controller.isExpanded("m-long-autospace"))
        }
}
