package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG
import build.raft.app.markdown.RaftMarkdownBody
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownFitWidth
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class ThreadCodeBlockWrapUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class MemoryStore : SharedPreferenceStore {
        val values = mutableMapOf<String, String?>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            values[key] = value
        }
    }

    private val store = MemoryStore()
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-code-block-wrap-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun setUp() {
        RaftDisplayPreferenceRuntime.resetForTest(store)
        PagerManager.register(livePager)
    }

    @AfterTest
    fun tearDown() {
        PagerManager.unregister(livePager)
        RaftDisplayPreferenceRuntime.resetForTest(null)
    }

    @Test
    fun wrapButtonShowsOnlyOnOverflowingBlockAndTogglesSharedPreference() =
        runRobolectricComposeUiTest {
            val fence = "```"
            val shortBlock = "$fence\nval x = 1\n$fence"
            val longBlock =
                "$fence\nconst veryLongLineThatExceedsTheNarrowPhoneViewportWidth = \"https://raft.build/docs/code-block-horizontal-scroll-and-wrap-toggle\";\n$fence"

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize().background(RaftColor.Canvas).padding(16.dp)) {
                            RaftMarkdownBody(
                                body = "$shortBlock\n\n$longBlock",
                                modifier = Modifier.width(260.dp),
                                isTagValid = { false },
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Both blocks expose Copy, but only the overflowing block exposes the Wrap lines toggle.
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG).assertCountEquals(2)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertCountEquals(1)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertIsOff()
            assertFalse(RaftDisplayPreferenceRuntime.codeBlockWrap)
            val unwrappedBounds = onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)[1].getUnclippedBoundsInRoot()
            val unwrappedHeightDp = (unwrappedBounds.bottom - unwrappedBounds.top).value

            // Tapping Wrap lines turns wrapping on, grows the overflowing block vertically, persists "wrap", and keeps the button visible.
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).performClick()
            waitForIdle()
            assertTrue(RaftDisplayPreferenceRuntime.codeBlockWrap)
            assertEquals("wrap", store.values["raft_code_block_wrap"])
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertCountEquals(1)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertIsOn()
            val wrappedBounds = onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)[1].getUnclippedBoundsInRoot()
            val wrappedHeightDp = (wrappedBounds.bottom - wrappedBounds.top).value
            assertTrue(
                wrappedHeightDp > unwrappedHeightDp + 10f,
                "expected wrapped code block height ($wrappedHeightDp dp) to exceed single-line scroll height ($unwrappedHeightDp dp)",
            )

            // Tapping again restores horizontal scrolling ("scroll"), collapses height back, and keeps the button visible.
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).performClick()
            waitForIdle()
            assertFalse(RaftDisplayPreferenceRuntime.codeBlockWrap)
            assertEquals("scroll", store.values["raft_code_block_wrap"])
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertCountEquals(1)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertIsOff()
            val restoredBounds = onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)[1].getUnclippedBoundsInRoot()
            val restoredHeightDp = (restoredBounds.bottom - restoredBounds.top).value
            assertTrue(
                kotlin.math.abs(restoredHeightDp - unwrappedHeightDp) <= 2f,
                "expected restored scroll height ($restoredHeightDp dp) to match initial unwrapped height ($unwrappedHeightDp dp)",
            )
        }

    @Test
    fun fitWidthForcesWrapAndHidesWrapToggle() =
        runRobolectricComposeUiTest {
            val fence = "```"
            val shortBlock = "$fence\nval x = 1\n$fence"
            val longBlock =
                "$fence\nconst veryLongLineThatExceedsTheNarrowPhoneViewportWidth = \"https://raft.build/docs/code-block-horizontal-scroll-and-wrap-toggle\";\n$fence"

            assertFalse(RaftDisplayPreferenceRuntime.codeBlockWrap)
            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftMarkdownFitWidth provides true,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize().background(RaftColor.Canvas).padding(16.dp)) {
                            RaftMarkdownBody(
                                body = "$shortBlock\n\n$longBlock",
                                modifier = Modifier.width(260.dp),
                                isTagValid = { false },
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Share-image capture forces wrapping and hides the interactive Wrap lines toggle.
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG).assertCountEquals(2)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG).assertCountEquals(0)
            val shortBounds = onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)[0].getUnclippedBoundsInRoot()
            val longBounds = onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)[1].getUnclippedBoundsInRoot()
            val shortHeightDp = (shortBounds.bottom - shortBounds.top).value
            val longHeightDp = (longBounds.bottom - longBounds.top).value
            assertTrue(
                longHeightDp > shortHeightDp + 10f,
                "expected fit-width code block ($longHeightDp dp) to wrap taller than single-line block ($shortHeightDp dp)",
            )
        }
}
