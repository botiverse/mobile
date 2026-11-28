package build.raft.app.markdown

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.runRobolectricComposeUiTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class RaftMermaidExportUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "raft-mermaid-export-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun registerPager() = PagerManager.register(livePager)

    @AfterTest
    fun unregisterPager() = PagerManager.unregister(livePager)

    @Test
    fun mermaidSceneRasterizesToValidPngBytes() =
        runRobolectricComposeUiTest {
            val rendered = assertIs<RaftMermaidLayoutResult.Rendered>(raftMermaidLayout("graph TD\nA[Start] --> B[End]"))
            var pngBytes: ByteArray? = null

            setContent {
                val textMeasurer = rememberTextMeasurer()
                LaunchedEffect(rendered) {
                    pngBytes = raftMermaidSceneToPngBytes(rendered.scene, textMeasurer, TextStyle.Default)
                }
            }

            waitForIdle()
            val bytes = assertNotNull(pngBytes, "Expected non-null PNG byte array")
            assertTrue(bytes.size > 64, "Expected PNG payload larger than header, got ${bytes.size}")
            // Standard 8-byte PNG signature: 89 50 4E 47 0D 0A 1A 0A
            assertEquals(
                listOf(0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(), 0x0D.toByte(), 0x0A.toByte(), 0x1A.toByte(), 0x0A.toByte()),
                bytes.take(8),
            )
        }

    @Test
    fun mermaidDownloadMenuExposesEnabledSourcePngAndSvgWhenScenePresent() =
        runRobolectricComposeUiTest {
            val rendered = assertIs<RaftMermaidLayoutResult.Rendered>(raftMermaidLayout("graph TD\nA --> B"))

            setContent {
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftMermaidCard(
                        code = "graph TD\nA --> B",
                        diagramWidth = rendered.scene.width.toFloat(),
                        diagramHeight = rendered.scene.height.toFloat(),
                        scene = rendered.scene,
                        codeContent = { Box {} },
                        diagramContent = { _, _, _, modifier -> Box(modifier) },
                    )
                }
            }

            waitForIdle()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_MENU_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_SOURCE_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsEnabled()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_PNG_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsEnabled()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_SVG_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsEnabled()
        }

    @Test
    fun mermaidDownloadMenuDisablesPngAndSvgWhenSceneIsNull() =
        runRobolectricComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftMermaidCard(
                        code = "graph TD\nA --> B",
                        diagramWidth = 100f,
                        diagramHeight = 100f,
                        scene = null,
                        codeContent = { Box {} },
                        diagramContent = { _, _, _, modifier -> Box(modifier) },
                    )
                }
            }

            waitForIdle()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_MENU_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_SOURCE_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsEnabled()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_PNG_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsNotEnabled()
            onNodeWithTag(RAFT_MERMAID_DOWNLOAD_SVG_TAG, useUnmergedTree = true).assertIsDisplayed().assertIsNotEnabled()
        }
}
