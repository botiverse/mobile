package build.raft.designsystem

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftDisclosure
import build.raft.designsystem.components.RaftKeyValueList
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [RaftKeyValueList] and [RaftDisclosure], the form parts of the web runtime config form. */
@OptIn(ExperimentalTestApi::class)
class RaftFormLayoutPartsTest {
    @Test
    fun keyValueRowsAreNamedAndAddAndRemoveEditTheList() =
        runComposeUiTest {
            var entries by mutableStateOf(listOf("API_URL" to "https://example.com"))
            setContent {
                RaftTheme {
                    RaftKeyValueList(
                        entries = entries,
                        onChange = { entries = it },
                        addLabel = "Add variable",
                        keyLabel = "Environment variable name",
                        valueLabel = { "Value for $it" },
                        removeLabel = "Remove environment variable",
                        modifier = Modifier.width(358.dp),
                    )
                }
            }
            onNodeWithContentDescription("Environment variable name").assertExists()
            onNodeWithContentDescription("Value for API_URL").assertExists()
            onNodeWithText("Add variable").performClick()
            waitForIdle()
            assertEquals(listOf("API_URL" to "https://example.com", "" to ""), entries)
            onAllNodesWithContentDescription("Remove environment variable").assertCountEquals(2)
            onAllNodesWithContentDescription("Remove environment variable")[0].performClick()
            waitForIdle()
            assertEquals(listOf("" to ""), entries)
        }

    @Test
    fun theNameFieldTakesAThirdOfTheRow() =
        runComposeUiTest {
            setContent {
                RaftTheme {
                    RaftKeyValueList(
                        entries = listOf("A" to "b"),
                        onChange = {},
                        addLabel = "Add variable",
                        keyLabel = "Name",
                        valueLabel = { "Value" },
                        removeLabel = "Remove",
                        modifier = Modifier.width(360.dp),
                    )
                }
            }
            val name = onNodeWithContentDescription("Name").getBoundsInRoot()
            assertEquals(120f, (name.right - name.left).value, 1f)
        }

    @Test
    fun theDisclosureShowsItsGroupOnlyWhileOpenAndSaysSo() =
        runComposeUiTest {
            setContent {
                RaftTheme {
                    var open by remember { mutableStateOf(false) }
                    RaftDisclosure(title = "Advanced", open = open, onOpenChange = { open = it }) {
                        RaftText("Inside")
                    }
                }
            }
            onNodeWithText("Inside").assertDoesNotExist()
            onNodeWithText("Advanced", useUnmergedTree = true).assertExists()
            onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).assertExists()
            onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performClick()
            waitForIdle()
            onNodeWithText("Inside").assertExists()
            onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).assertExists()
            val toggle = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).getBoundsInRoot()
            val inside = onNodeWithText("Inside").getBoundsInRoot()
            assertTrue(inside.top >= toggle.bottom + 12.dp - 0.5.dp, "the group sits 12dp under the toggle")
        }
}
