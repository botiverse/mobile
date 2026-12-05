package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftChoiceList
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftChoiceListMetaGroup
import build.raft.designsystem.components.RaftChoiceListMetaLine
import build.raft.designsystem.components.RaftChoiceListMetaTestTags
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * raft-ui 0.115.0 ChoiceList meta line in groups (botiverse/slock#18260, the Move Agent target
 * rows): it wraps by whole groups, shows no "·" where a group starts a line, breaks a group wider
 * than the row only between facts, and drops blank facts and empty groups.
 */
@OptIn(ExperimentalTestApi::class)
class RaftChoiceListMetaLineUiTest {
    private fun facts(vararg facts: String) = RaftChoiceListMetaGroup.Facts(facts.map(::AnnotatedString), Modifier.testTag(INFO))

    /** A 200dp node standing in for a computer's runtime marks. */
    private val marks = RaftChoiceListMetaGroup.Content(Modifier.testTag(MARKS)) { Box(Modifier.width(200.dp).height(16.dp)) }

    private fun ComposeUiTest.line(width: Dp, groups: List<RaftChoiceListMetaGroup>): (Dp) -> Unit {
        var shown by mutableStateOf(width)
        setContent {
            RaftTheme {
                Box(Modifier.width(shown)) { RaftChoiceListMetaLine(groups) }
            }
        }
        waitForIdle()
        return {
            shown = it
            waitForIdle()
        }
    }

    private fun ComposeUiTest.placedSeparators(): Int =
        onAllNodesWithTag(RaftChoiceListMetaTestTags.Separator, useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }

    private fun ComposeUiTest.factNodes(): List<SemanticsNode> =
        onAllNodesWithTag(RaftChoiceListMetaTestTags.Fact, useUnmergedTree = true).fetchSemanticsNodes()

    private fun SemanticsNode.text(): String = config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun ComposeUiTest.bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun theNextGroupMovesWholeToTheNextLineWithNoSeparatorBeforeIt() =
        runComposeUiTest {
            val resize = line(800.dp, listOf(marks, facts("4 agents", "RAM 69% used")))
            // Wide: both groups on one line, "·" between them.
            var marksBounds = bounds(MARKS)
            var infoBounds = bounds(INFO)
            assertTrue(infoBounds.top < marksBounds.bottom && marksBounds.top < infoBounds.bottom, "one line: marks=$marksBounds info=$infoBounds")
            assertEquals(1, placedSeparators())

            // 260dp: the info no longer fits beside the 200dp marks; it moves whole under them.
            resize(260.dp)
            marksBounds = bounds(MARKS)
            infoBounds = bounds(INFO)
            assertTrue(infoBounds.top >= marksBounds.bottom, "the info wraps under the marks: marks=$marksBounds info=$infoBounds")
            assertEquals(marksBounds.left, infoBounds.left, "the wrapped group starts the line")
            assertEquals(0, placedSeparators(), "no \"·\" at the start of a line")
            val tops = factNodes().map { it.boundsInRoot.top }.distinct()
            assertEquals(1, tops.size, "the info fits the row by itself: it stays on one line, uncut")
            assertEquals(listOf("4 agents", "RAM 69% used"), factNodes().map { it.text() })
        }

    @Test
    fun aGroupWiderThanTheRowBreaksOnlyBetweenItsFacts() =
        runComposeUiTest {
            val resize = line(800.dp, listOf(facts("4 agents", "RAM 69% used", "Disk 88% used")))
            val oneLineHeight = factNodes().first().boundsInRoot.height
            resize(120.dp)
            val nodes = factNodes()
            assertEquals(listOf("4 agents", "RAM 69% used", "Disk 88% used"), nodes.map { it.text() }, "every fact whole")
            assertTrue(nodes.map { it.boundsInRoot.top }.distinct().size > 1, "the group breaks onto more lines")
            nodes.forEach { node ->
                assertEquals(oneLineHeight, node.boundsInRoot.height, "\"${node.text()}\" is never broken inside")
            }
            assertEquals(0, placedSeparators(), "one group: no \"·\" before it")
        }

    @Test
    fun blankFactsAndEmptyGroupsAreDropped() =
        runComposeUiTest {
            line(800.dp, listOf(RaftChoiceListMetaGroup.Facts(listOf(AnnotatedString(" "))), facts("", "4 agents", "  ")))
            assertEquals(listOf("4 agents"), factNodes().map { it.text() })
            // The empty group is not drawn: the one left starts the line, no "·" before it.
            assertEquals(1, onAllNodesWithTag(RaftChoiceListMetaTestTags.Separator, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, placedSeparators())
        }

    @Test
    fun inAChoiceListTheGroupedLineIsTheSecondOfTwoLines() =
        runComposeUiTest {
            setContent {
                RaftTheme {
                    Box(Modifier.width(358.dp)) {
                        RaftChoiceList(
                            items =
                                listOf(
                                    RaftChoiceListItem(
                                        value = "c0",
                                        label = "Studio Mac",
                                        descriptions = listOf(AnnotatedString("Claude Max · 5h 28% used"), AnnotatedString("Third line")),
                                        metaGroups = listOf(facts("4 agents", "RAM 69% used")),
                                    ),
                                ),
                            value = "c0",
                            onValueChange = {},
                            searchPlaceholder = "Search",
                            clearSearchLabel = "Clear",
                            noMatchLabel = "No matches",
                            emptyLabel = "Nothing",
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("Claude Max · 5h 28% used", useUnmergedTree = true).fetchSemanticsNode()
            assertEquals(1, onAllNodesWithTag(RaftChoiceListMetaTestTags.Line, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertTrue(
                runCatching { onNodeWithText("Third line", useUnmergedTree = true).fetchSemanticsNode() }.isFailure,
                "with a grouped line, one description shows",
            )
            assertEquals(listOf("4 agents", "RAM 69% used"), factNodes().map { it.text() })
        }

    private companion object {
        const val MARKS = "marks"
        const val INFO = "info"
    }
}
