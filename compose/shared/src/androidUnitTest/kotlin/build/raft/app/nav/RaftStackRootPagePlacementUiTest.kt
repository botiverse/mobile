package build.raft.app.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.shell.attachProbe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The stack's root page (the app shell) is measured but not placed while a settled page covers it,
 * gated on [RaftMobileStackMotion.rootShown] with `raftPlacedWhen` (read in measure): the
 * placement-only gate class behind iOS d18064e4 / 66b84b7c, "LayoutNode should be attached to an
 * owner", where a flip re-placed the host from a cached MeasureResult still holding a dropped child.
 *
 * The root page drops one of its root nodes while covered, or in the very frame the pop shows it
 * again, and the pop must place only live nodes and measure or place no detached node
 * ([attachProbe]). The JVM does not reproduce the iOS throw (see AppShellKeptAliveTabReshowUiTest),
 * and the root page's gated node takes no outside modifier, so this covers the scenario only.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class RaftStackRootPagePlacementUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val detachedLayout = mutableListOf<String>()
    private var roots by mutableStateOf(listOf("list", "detail"))

    private fun ComposeUiTest.launch(): RaftPageStack {
        val stack = RaftPageStack()
        setContent {
            RaftMobilePageStackDisplay(stack) { page ->
                if (page === stack.pages.first()) {
                    roots.forEach { root ->
                        key(root) {
                            Box(Modifier.fillMaxSize().attachProbe("root:$root", detachedLayout).testTag("root:$root"))
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize().testTag(PAGE))
                }
            }
        }
        waitForIdle()
        return stack
    }

    private fun ComposeUiTest.push(stack: RaftPageStack) {
        runOnIdle { stack.open("about", JsonObject(emptyMap()), from = stack.pages.last()) }
        waitForIdle()
        onNodeWithTag(PAGE).assertIsDisplayed()
        roots.forEach { root ->
            val nodes = onAllNodesWithTag("root:$root", useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(nodes.none { it.layoutInfo.isPlaced }, "root:$root is covered (not placed)")
        }
    }

    private fun ComposeUiTest.assertRootShown(live: List<String>, gone: List<String>) {
        live.forEach { onNodeWithTag("root:$it").assertIsDisplayed() }
        gone.forEach { onAllNodesWithTag("root:$it", useUnmergedTree = true).assertCountEquals(0) }
        assertEquals(emptyList<String>(), detachedLayout, "no detached node was measured or placed")
    }

    @Test
    fun rootPageDropsARootNodeWhileCoveredThenIsShownByThePop() =
        runRobolectricComposeUiTest {
            val stack = launch()
            assertRootShown(live = listOf("list", "detail"), gone = emptyList())
            push(stack)
            roots = listOf("list")
            waitForIdle()

            runOnIdle { stack.back() }
            waitForIdle()

            assertEquals(1, stack.pages.size)
            assertRootShown(live = listOf("list"), gone = listOf("detail"))
        }

    @Test
    fun rootPageDropsARootNodeOnTheFrameThePopShowsIt() =
        runRobolectricComposeUiTest {
            val stack = launch()
            repeat(2) {
                roots = listOf("list", "detail")
                waitForIdle()
                push(stack)

                runOnIdle {
                    roots = listOf("list")
                    stack.back()
                }
                waitForIdle()

                assertEquals(1, stack.pages.size)
                assertRootShown(live = listOf("list"), gone = listOf("detail"))
            }
        }

    private companion object {
        const val PAGE = "page"
    }
}
