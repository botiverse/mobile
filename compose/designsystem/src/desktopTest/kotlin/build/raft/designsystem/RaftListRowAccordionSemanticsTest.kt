package build.raft.designsystem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import build.raft.designsystem.components.RaftListRowAccordionItem
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowGroupHeading
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class RaftListRowAccordionSemanticsTest {
    @Test
    fun rowOpensAndClosesItsPanelByTapAndByScreenReaderAction() =
        runComposeUiTest {
            setContent {
                RaftTheme(RaftAppearance.Light) {
                    var open by remember { mutableStateOf(false) }
                    RaftListRowGroup {
                        RaftListRowAccordionItem(
                            title = "Computer",
                            expanded = open,
                            onExpandedChange = { open = it },
                            modifier = Modifier.testTag("row"),
                            panelModifier = Modifier.testTag("panel"),
                        ) {
                            RaftText("macOS")
                        }
                    }
                }
            }
            onNodeWithTag("panel").assertDoesNotExist()
            onNodeWithTag("row").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            onNodeWithTag("row").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Collapse))

            onNodeWithTag("row").performClick()
            onNodeWithTag("panel").assertIsDisplayed()
            onNodeWithTag("row").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Expand))

            onNodeWithTag("row").performSemanticsAction(SemanticsActions.Collapse)
            onNodeWithTag("panel").assertDoesNotExist()

            onNodeWithTag("row").performSemanticsAction(SemanticsActions.Expand)
            onNodeWithTag("panel").assertIsDisplayed()
        }

    @Test
    fun groupHeadingIsAHeading() =
        runComposeUiTest {
            setContent { RaftTheme(RaftAppearance.Light) { RaftListRowGroupHeading("Runs on") } }
            onNodeWithText("Runs on").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }
}
