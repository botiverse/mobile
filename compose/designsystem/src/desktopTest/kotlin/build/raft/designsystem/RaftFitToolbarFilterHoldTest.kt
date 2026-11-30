package build.raft.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarAction
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.components.RaftFitToolbarOption
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * While a filter's menu is open the filters hold their order and Clear all holds whether it shows
 * (raft-design fit-toolbar.md, web slock#17594); closing the menu applies both at once. The page
 * orders its filters applied first, as the Tasks and Computers toolbars do.
 */
@OptIn(ExperimentalTestApi::class)
class RaftFitToolbarFilterHoldTest {
    private var runtimeApplied by mutableStateOf(false)
    private var pageMenuOpen by mutableStateOf(false)

    private fun ComposeUiTest.toolbar() {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                Box(Modifier.width(1024.dp)) {
                    val status = choice("status", "Status")
                    val runtime = choice("runtime", "Runtime")
                    RaftFitToolbar(
                        filters = if (runtimeApplied) listOf(runtime, status) else listOf(status, runtime),
                        filtersEnd =
                            if (runtimeApplied) {
                                RaftFitToolbarAction(text = "Clear all", icon = { Spacer(Modifier.size(14.dp)) }, onClick = {}, testTag = "clear")
                            } else {
                                null
                            },
                        filterMenuOpen = pageMenuOpen,
                    )
                }
            }
        }
    }

    @Test
    fun aPickInAnOpenMenuMovesNothingUntilItCloses() =
        runComposeUiTest {
            toolbar()
            onNodeWithTag("runtime").performClick()
            waitForIdle()
            assertTrue(isShown("runtime-close"), "the Runtime menu opens")

            runtimeApplied = true
            waitForIdle()
            assertTrue(left("status") < left("runtime"), "Runtime holds its place while its menu is open")
            assertFalse(isShown("clear"), "Clear all does not appear while the menu is open")

            onNodeWithTag("runtime-close").performClick()
            waitForIdle()
            assertTrue(left("runtime") < left("status"), "closing the menu puts the applied Runtime first")
            assertTrue(isShown("clear"), "and shows Clear all")
        }

    @Test
    fun clearAllStaysWhileTheMenuThatUnappliedItIsOpen() =
        runComposeUiTest {
            runtimeApplied = true
            toolbar()
            waitForIdle()
            assertTrue(left("runtime") < left("status"))
            onNodeWithTag("runtime").performClick()
            waitForIdle()

            runtimeApplied = false
            waitForIdle()
            assertTrue(left("runtime") < left("status"), "Runtime holds first while its menu is open")
            assertTrue(isShown("clear"), "Clear all holds while the menu is open")

            onNodeWithTag("runtime-close").performClick()
            waitForIdle()
            assertTrue(left("status") < left("runtime"), "closing restores the page's order")
            assertFalse(isShown("clear"), "and hides Clear all")
        }

    @Test
    fun aPickerThePageDrawsHoldsThroughFilterMenuOpen() =
        runComposeUiTest {
            toolbar()
            pageMenuOpen = true
            waitForIdle()
            runtimeApplied = true
            waitForIdle()
            assertTrue(left("status") < left("runtime"), "held while the page's picker is open")
            assertFalse(isShown("clear"))

            pageMenuOpen = false
            waitForIdle()
            assertTrue(left("runtime") < left("status"), "reordered once it closes")
            assertTrue(isShown("clear"))
        }

    private fun choice(tag: String, name: String) =
        RaftFitToolbarChoice(
            text = name,
            icon = { Spacer(Modifier.size(14.dp)) },
            options = listOf(RaftFitToolbarOption("a", "A")),
            selectedKey = null,
            onSelect = {},
            heading = name,
            testTag = tag,
            menu = { close ->
                RaftText("$tag-menu", Modifier.clickable { close() }.testTag("$tag-close"))
            },
        )

    private fun ComposeUiTest.isShown(tag: String): Boolean = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.left(tag: String): Float = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.left
}
