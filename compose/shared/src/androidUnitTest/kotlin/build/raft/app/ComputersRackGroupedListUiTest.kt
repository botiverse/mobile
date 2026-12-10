package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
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
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.resources.StringDesc
import build.raft.app.data.stringDescLocaleType
import build.raft.designsystem.components.LocalRaftSafeAreaInsets
import build.raft.designsystem.components.RaftSafeAreaInsets
import build.raft.designsystem.components.raftConsumeSafeAreaHorizontal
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
 * The grouped Computers list with more runtimes than a phone's width holds as columns (artin,
 * dm #213): the runtime header used to sit between "4 computers need attention" and the first
 * group, six cut names over a blank band that read as an empty section, the same count shown
 * twice; on a wide window it sat far above the values. Now: no header at any width; each block
 * names its own cells, wrapping on a phone and in one row on a wide window; the counts row's
 * "N need attention" is the filter link and the summary does not repeat it; the first group title
 * sits right under the toolbar.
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

    private fun ComposeUiTest.cellsOf(computerId: String): List<DpRect> {
        val cells = onAllNodes(hasTestTag(RaftComputersRackTags.Cell) and hasAnyAncestor(hasTestTag("rack-metrics-$computerId")), useUnmergedTree = true)
        return List(cells.fetchSemanticsNodes().size) { cells[it].getBoundsInRoot() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h2000dp")
    fun phoneNamesEachCellAndLinksTheAttentionCount() = runRobolectricComposeUiTest {
        val intents = mutableListOf<RaftComputersRackToolbarIntent>()
        setContent { ComputersRackGroupedListFixture.Content(RaftAppearance.Dark, onToolbarIntent = { intents += it }) }
        waitForIdle()

        // Each block names its own runtimes: artin-fluence-claude has Claude, Codex and Antigravity, no blank Grok / Kimi cell.
        onAllNodes(
            hasTestTag(RaftComputersRackTags.CellLabel) and hasAnyAncestor(hasTestTag("rack-metrics-artin-fluence-claude")),
            useUnmergedTree = true,
        ).assertCountEquals(3)
        // lab-gpu's six cells (five runtimes and Other) wrap three a line.
        val lab = cellsOf("lab-gpu")
        assertEquals(6, lab.size)
        assertEquals(2, lab.map { it.top }.distinct().size, "lab-gpu cell rows: $lab")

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
        // The labels do render (unmerged)...
        assertTrue(onAllNodes(hasTestTag(RaftComputersRackTags.CellLabel), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "no cell labels found")
        // ...but the merged tree a screen reader walks has no node whose text is a bare short name
        // ("Claude"): without clearAndSetSemantics the label's Text merges up into its row.
        val spoken = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
        assertTrue(spoken.none { it == "Claude" || it == "Codex" }, "short runtime names are announced: $spoken")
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
    @Config(sdk = [34], qualifiers = "w800dp-h2000dp")
    fun aLandscapePhonesSafeAreaNarrowsTheCells() = runRobolectricComposeUiTest {
        // 800dp less the 16dp edges holds seven 96dp cells a line, but not once a cutout and a
        // side bar take 48dp each: counted without them, every cell would be cut under 96dp.
        setContent {
            CompositionLocalProvider(LocalRaftSafeAreaInsets provides RaftSafeAreaInsets(left = 48.dp, right = 48.dp)) {
                ComputersRackGroupedListFixture.Content(RaftAppearance.Dark)
            }
        }
        waitForIdle()

        val lab = cellsOf("lab-gpu")
        assertEquals(6, lab.size)
        lab.forEach { assertTrue(it.right - it.left >= 96.dp, "lab-gpu cell ${it.right - it.left} narrower than 96dp: $lab") }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h2000dp")
    fun aConsumedSideInsetIsNotSubtractedTwice() = runRobolectricComposeUiTest {
        // Like a nav rail that already consumed the start inset: only the 48dp end inset is padded,
        // so 800dp less the edges and 120dp holds six 96dp cells a line; counting both insets would
        // leave 528dp and wrap them.
        setContent {
            CompositionLocalProvider(LocalRaftSafeAreaInsets provides RaftSafeAreaInsets(left = 120.dp, right = 120.dp)) {
                Box(Modifier.raftConsumeSafeAreaHorizontal(WindowInsetsSides.Start)) {
                    ComputersRackGroupedListFixture.Content(RaftAppearance.Dark)
                }
            }
        }
        waitForIdle()

        val lab = cellsOf("lab-gpu")
        assertEquals(6, lab.size)
        assertEquals(1, lab.map { it.top }.distinct().size, "lab-gpu cell rows: $lab")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1200dp-h1400dp")
    fun wideWindowNamesEachCellInOneRow() = runRobolectricComposeUiTest {
        setContent { ComputersRackGroupedListFixture.Content(RaftAppearance.Dark, summaryInHeader = true) }
        waitForIdle()

        // No shared header far above the values: each block names its own cells, all on one line.
        onAllNodes(
            hasTestTag(RaftComputersRackTags.CellLabel) and hasAnyAncestor(hasTestTag("rack-metrics-artin-fluence-claude")),
            useUnmergedTree = true,
        ).assertCountEquals(3)
        val lab = cellsOf("lab-gpu")
        assertEquals(6, lab.size)
        assertEquals(1, lab.map { it.top }.distinct().size, "lab-gpu cell rows: $lab")
        lab.forEach { assertTrue(it.right - it.left >= 96.dp, "lab-gpu cell ${it.right - it.left} narrower than 96dp") }
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).assertDoesNotExist()
        // Web keeps "4 computers need attention" under the toolbar beside the head's counts on a wide page.
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertTextEquals("4 computers need attention")
    }
}
