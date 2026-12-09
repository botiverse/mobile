package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.resources.StringDesc
import build.raft.app.data.stringDescLocaleType
import build.raft.designsystem.components.LocalRaftSafeAreaInsets
import build.raft.designsystem.components.RaftSafeAreaInsets
import build.raft.designsystem.theme.RaftAppearance
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The phone's grouped Computers list with more runtimes than its width holds as columns (artin,
 * dm #213): the runtime header used to sit between "4 computers need attention" and the first
 * group, six cut names over a blank band that read as an empty section, the same count shown
 * twice. Now: no header; each block names its own cells; the counts row's "N need attention" is
 * the filter link and the summary does not repeat it; the first group title sits right under the
 * toolbar. A window wide enough for every column keeps web's table: one sticky header, every block's
 * cells under it.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class ComputersRackGroupedListUiTest {
    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h2000dp")
    fun phoneDropsTheRuntimeHeaderNamesEachCellAndLinksTheAttentionCount() = runRobolectricComposeUiTest {
        val intents = mutableListOf<RaftComputersRackToolbarIntent>()
        setContent { ComputersRackGroupedListFixture.Content(RaftAppearance.Dark, onToolbarIntent = { intents += it }) }
        waitForIdle()

        // No header of cut runtime names above the groups.
        onNodeWithTag(RaftComputersRackTags.ListHeader).assertDoesNotExist()
        // Each block names its own runtimes: artin-fluence-claude has Claude, Codex and Antigravity, no blank Grok / Kimi cell.
        onAllNodes(
            hasTestTag(RaftComputersRackTags.CellLabel) and hasAnyAncestor(hasTestTag("rack-metrics-artin-fluence-claude")),
            useUnmergedTree = true,
        ).assertCountEquals(3)

        // "4 computers need attention" is not a line of its own under the toolbar: the counts row links it.
        onNodeWithTag(COMPUTERS_ATTENTION_SUMMARY_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).assertTextEquals("4\u00A0need\u00A0attention")
        // A screen reader hears what the link does, not only the count.
        assertEquals(
            "Show computers needing attention",
            onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        // A cell's name is for the eye: the cell under it already says its runtime.
        onAllNodes(hasTestTag(RaftComputersRackTags.CellLabel) and hasText("Claude", substring = true)).assertCountEquals(0)
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).performClick()
        assertEquals(
            listOf<RaftComputersRackToolbarIntent>(RaftComputersRackToolbarIntent.SetStatus(RaftComputersRackStatusFilter.Attention)),
            intents.toList(),
        )

        // The first group's title sits right under the toolbar (its own 8dp above the title): no header, no band.
        val toolbarBottom = onNodeWithTag(RaftComputersRackTags.Toolbar).getBoundsInRoot().bottom
        val firstTitle = onNodeWithTag("${RaftComputersRackTags.GroupTitle}-prefix:artin-fluence-row").getBoundsInRoot()
        assertTrue(firstTitle.top - toolbarBottom <= 8.dp, "first group title ${firstTitle.top} under the toolbar's bottom $toolbarBottom")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w620dp-h400dp")
    fun aLandscapePhonesSafeAreaCountsAgainstTheRuntimeTable() = runRobolectricComposeUiTest {
        // 620dp less the 16dp edges holds the table's 560dp, but not once a cutout and a side bar
        // take 48dp each: the blocks would cut every cell under the header again.
        setContent {
            CompositionLocalProvider(LocalRaftSafeAreaInsets provides RaftSafeAreaInsets(left = 48.dp, right = 48.dp)) {
                ComputersRackGroupedListFixture.Content(RaftAppearance.Dark)
            }
        }
        waitForIdle()

        onNodeWithTag(RaftComputersRackTags.ListHeader).assertDoesNotExist()
        onAllNodes(
            hasTestTag(RaftComputersRackTags.CellLabel) and hasAnyAncestor(hasTestTag("rack-metrics-artin-fluence-claude")),
            useUnmergedTree = true,
        ).assertCountEquals(3)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1000dp-h1400dp")
    fun wideWindowKeepsOneHeaderOverEveryBlocksCells() = runRobolectricComposeUiTest {
        setContent { ComputersRackGroupedListFixture.Content(RaftAppearance.Dark, summaryInHeader = true) }
        waitForIdle()

        onNodeWithTag(RaftComputersRackTags.ListHeader).assertExists()
        onAllNodesWithTag(RaftComputersRackTags.CellLabel, useUnmergedTree = true).assertCountEquals(0)
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).assertDoesNotExist()
        // Web keeps "4 computers need attention" under the toolbar beside the head's counts on a wide page.
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertTextEquals("4 computers need attention")
        // The header sits above every group title.
        val header = onNodeWithTag(RaftComputersRackTags.ListHeader).getBoundsInRoot()
        val firstTitle = onNodeWithTag("${RaftComputersRackTags.GroupTitle}-prefix:artin-fluence-row").getBoundsInRoot()
        assertTrue(header.bottom <= firstTitle.top, "header ${header.bottom} above the first group title ${firstTitle.top}")
    }
}
