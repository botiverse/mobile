package build.raft.designsystem

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftTagFilter
import build.raft.designsystem.components.RaftTagFilterMaxTagCount
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * RaftTagFilter's names, keyboard and focus, as raft-ui tag-filter.browser.test.tsx: the trigger
 * names every value, each × its own; two Tab stops (the trigger, the clear ×); `+N` hidden from
 * screen readers; after a × removes a value or clears the filter, focus is on the trigger.
 */
@OptIn(ExperimentalTestApi::class)
class RaftTagFilterTest {
    private val people = listOf("Kirby", "Tenny", "Lagoon", "Scout", "Artea", "huxijin")

    private fun ComposeUiTest.filter(
        initial: List<String>,
        width: Int = 360,
        maxTagCount: RaftTagFilterMaxTagCount = RaftTagFilterMaxTagCount.Responsive,
    ): () -> List<String> {
        var value by mutableStateOf(initial)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                focusManager = LocalFocusManager.current
                Column(Modifier.width(width.dp)) {
                    Box(Modifier.size(10.dp).testTag("before").focusable())
                    RaftTagFilter(
                        name = "Assignee",
                        labels = value,
                        onOpen = {},
                        onRemove = { i -> value = value.filterIndexed { j, _ -> j != i } },
                        onClear = { value = emptyList() },
                        maxTagCount = maxTagCount,
                    )
                }
            }
        }
        return { value }
    }

    private lateinit var focusManager: FocusManager

    @Test
    fun theTriggerNamesEveryValueAndEachXItsOwn() =
        runComposeUiTest {
            filter(listOf("Kirby", "Tenny"))
            onNodeWithContentDescription("Assignee: Kirby, Tenny").assertExists()
            onNodeWithContentDescription("Remove Kirby").assertExists()
            onNodeWithContentDescription("Remove Tenny").assertExists()
            onNodeWithContentDescription("Clear Assignee").assertExists()
        }

    @Test
    fun responsiveFoldsIntoAHiddenMore() =
        runComposeUiTest {
            filter(people, width = 240)
            val removes = onAllNodesWithContentDescription("Remove ", substring = true).fetchSemanticsNodes().size
            assertTrue(removes in 1 until people.size, "some tags fold: $removes of ${people.size} show")
            assertEquals(0, onAllNodesWithText("+", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size, "+N is hidden")
            onNodeWithContentDescription("Assignee: ${people.joinToString(", ")}").assertExists()
        }

    @Test
    fun noneWrapsEveryTag() =
        runComposeUiTest {
            filter(people, width = 240, maxTagCount = RaftTagFilterMaxTagCount.None)
            assertEquals(people.size, onAllNodesWithContentDescription("Remove ", substring = true).fetchSemanticsNodes().size)
        }

    @Test
    fun twoTabStopsTheTriggerAndTheClearX() =
        runComposeUiTest {
            filter(listOf("Kirby", "Tenny"))
            onNodeWithTag("before").requestFocus()
            runOnIdle { focusManager.moveFocus(FocusDirection.Next) }
            onNodeWithContentDescription("Assignee: Kirby, Tenny").assertIsFocused()
            runOnIdle { focusManager.moveFocus(FocusDirection.Next) }
            onNodeWithContentDescription("Clear Assignee").assertIsFocused()
        }

    @Test
    fun clearingFocusesTheTrigger() =
        runComposeUiTest {
            val value = filter(listOf("Kirby", "Tenny"))
            onNodeWithContentDescription("Clear Assignee").performClick()
            waitForIdle()
            assertEquals(emptyList(), value())
            onNodeWithText("Assignee").assertIsFocused()
        }

    @Test
    fun removingATagFocusesTheTrigger() =
        runComposeUiTest {
            val value = filter(listOf("Kirby", "Tenny"))
            onNodeWithContentDescription("Remove Kirby").performClick()
            waitForIdle()
            assertEquals(listOf("Tenny"), value())
            onNodeWithContentDescription("Assignee: Tenny").assertIsFocused()
        }
}
