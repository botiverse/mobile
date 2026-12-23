package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG
import build.raft.app.thread.ThreadMessageCutPreviewBody
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #proj-mobile:#743: a message opened from Activity is formatted before its full text arrives, and opens nothing yet. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class ThreadMessageCutPreviewBodyUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-message-cut-preview-body-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun setUp() = PagerManager.register(livePager)

    @AfterTest
    fun tearDown() = PagerManager.unregister(livePager)

    @Test
    fun aCutPreviewIsFormattedAndItsLinksAndMentionsOpenNothing() =
        runRobolectricComposeUiTest {
            setContent { Preview("Hi @alice, read [the guide](https://raft.build/guide) and **do this fir…") }
            waitForIdle()

            val shown = textContaining("the guide")
            assertFalse("**" in shown.text || "](" in shown.text, shown.text)
            assertTrue(shown.text.endsWith("do this fir…"), shown.text)
            assertTrue(shown.spanStyles.any { (it.item.fontWeight ?: FontWeight.Normal) > FontWeight.Normal }, "bold")
            assertEquals(emptyList(), shown.getLinkAnnotations(0, shown.length))
        }

    @Test
    fun aCodeBlockCutHalfwayIsACodeBlockWithNoButtons() =
        runRobolectricComposeUiTest {
            setContent { Preview("Run this:\n```sh\nmake al…") }
            waitForIdle()

            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG, useUnmergedTree = true).assertCountEquals(1)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG, useUnmergedTree = true).assertCountEquals(0)
        }

    @androidx.compose.runtime.Composable
    private fun Preview(preview: String) {
        val pager = remember { livePager }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                Column {
                    ThreadMessageCutPreviewBody(
                        preview = preview,
                        fillWidth = true,
                        textStyle = TextStyle.Default,
                        highlightedMentions = emptySet(),
                        isTagValid = { true },
                        resolveTagLabel = null,
                    )
                }
            }
        }
    }

    private fun SemanticsNodeInteractionsProvider.textContaining(words: String) =
        onNode(hasText(words, substring = true), useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.single()
}
