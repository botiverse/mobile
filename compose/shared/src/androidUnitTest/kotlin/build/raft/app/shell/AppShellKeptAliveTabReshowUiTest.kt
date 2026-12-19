package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Constraints
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.runRobolectricComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A kept-alive app-shell tab hidden and then shown again must not measure or place a detached
 * node (iOS 1.42.0 crash 66b84b7c, the same path as 1.41.1's d180: "LayoutNode should be attached
 * to an owner" from `RaftChildPage`'s placement block, 64 ms after the phone bar's
 * search -> activity switch, Activity having been opened earlier and kept alive while hidden).
 *
 * The real [AppShellTabFadeThroughStack] hosts each tab, and each tab's layer holds a host shaped
 * like `RaftAppShellChildTabHost` -> [RaftChildPage]: a fill-size Box gated by [raftPlacedWhen] on
 * its own `placed`, whose direct children are the page's root nodes. The page drops one of its root
 * nodes while hidden (or on the very frame it is shown again, as a page reacting to its active edge
 * does); a placement-only gate would then replay the host's cached MeasureResult on the re-show and
 * place the dropped, already detached child. Every root node carries [attachProbe], which records
 * any measure or placement of it while its node is detached.
 *
 * The JVM did not reproduce the iOS throw with the pre-fix gate (PR #7046), so besides "nothing
 * throws, only live nodes are placed, no detached measure/place" these pin the guard itself: the
 * re-show measures the tab's page host again (it is not just re-placed).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class AppShellKeptAliveTabReshowUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Shell {
        var selected by mutableStateOf("artifacts")
        var retained by mutableStateOf(listOf("home", "activity", "search", "settings", "artifacts"))
        /** Activity's root nodes while it is not the selected tab / while it is. */
        var activityHidden by mutableStateOf(listOf("list", "detail"))
        var activityShown by mutableStateOf(listOf("list", "detail"))
        val hostMeasures = mutableMapOf<String, Int>()
        val detachedLayout = mutableListOf<String>()

        fun measures(tab: String) = hostMeasures[tab] ?: 0
    }

    /** `RaftAppShellChildTabHost` -> `RaftChildPage`: the page's root nodes in a gated host Box. */
    @Composable
    private fun ChildTabPageHost(shell: Shell, tab: String, active: Boolean, placed: Boolean) {
        val placedState = remember { mutableStateOf(placed) }
        placedState.value = placed
        val placedModifier = remember(placedState) { Modifier.raftPlacedWhen { placedState.value } }
        Box(
            Modifier
                .fillMaxSize()
                .then(placedModifier)
                .layout { measurable, constraints ->
                    // Inside the gate: runs only when the page host node is measured again.
                    shell.hostMeasures[tab] = shell.measures(tab) + 1
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
        ) {
            val roots =
                when {
                    tab != "activity" -> listOf("list")
                    active -> shell.activityShown
                    else -> shell.activityHidden
                }
            roots.forEach { root ->
                key(root) {
                    Box(Modifier.fillMaxSize().attachProbe("$tab:$root", shell.detachedLayout).testTag("$tab:$root"))
                }
            }
        }
    }

    private fun ComposeUiTest.launch(shell: Shell) {
        setContent {
            AppShellTabFadeThroughStack(
                activeTab = shell.selected,
                tabs = shell.retained,
                // iOS has no fade through (Android's phone bar only); the iPhone 1.42.0 crash had none.
                fadeThrough = false,
                reducedMotion = false,
            ) { tab, active, placed ->
                ChildTabPageHost(shell, tab, active, placed)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.select(shell: Shell, tab: String) {
        shell.selected = tab
        waitForIdle()
    }

    private fun ComposeUiTest.assertShown(shell: Shell, tab: String, live: List<String>, gone: List<String>) {
        live.forEach { onNodeWithTag("$tab:$it").assertIsDisplayed() }
        gone.forEach { onAllNodesWithTag("$tab:$it", useUnmergedTree = true).assertCountEquals(0) }
        shell.retained.filter { it != tab }.forEach { other ->
            val nodes = onAllNodesWithTag("$other:list", useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(nodes.none { it.layoutInfo.isPlaced }, "$other is hidden (not placed)")
        }
        assertEquals(emptyList<String>(), shell.detachedLayout, "no detached node was measured or placed")
    }

    /** The 1.42.0 sequence: Activity opened, then artifacts -> search -> activity. */
    private fun ComposeUiTest.openActivityThenSearch(shell: Shell) {
        launch(shell)
        select(shell, "activity")
        assertShown(shell, "activity", live = listOf("list", "detail"), gone = emptyList())
        select(shell, "artifacts")
        select(shell, "search")
    }

    @Test
    fun activityDropsARootNodeWhileHiddenThenIsShownAgain() =
        runRobolectricComposeUiTest {
            val shell = Shell()
            openActivityThenSearch(shell)
            shell.activityHidden = listOf("list")
            shell.activityShown = listOf("list")
            waitForIdle()
            val measuresBefore = shell.measures("activity")

            select(shell, "activity")

            assertShown(shell, "activity", live = listOf("list"), gone = listOf("detail"))
            assertTrue(shell.measures("activity") > measuresBefore, "the re-show measures Activity's page host again")
        }

    @Test
    fun activityDropsARootNodeOnTheFrameItIsShownAgain() =
        runRobolectricComposeUiTest {
            val shell = Shell()
            // Hidden: list + detail; shown: list only, so the drop lands in the re-show frame itself.
            shell.activityShown = listOf("list")
            launch(shell)
            select(shell, "search")
            assertShown(shell, "search", live = listOf("list"), gone = emptyList())
            val measuresBefore = shell.measures("activity")

            select(shell, "activity")

            assertShown(shell, "activity", live = listOf("list"), gone = listOf("detail"))
            assertTrue(shell.measures("activity") > measuresBefore, "the re-show measures Activity's page host again")

            // Hidden and shown again once more: the detail comes back while hidden, goes on re-show.
            select(shell, "search")
            select(shell, "activity")
            assertShown(shell, "activity", live = listOf("list"), gone = listOf("detail"))
        }

    @Test
    fun activityGainsAndDropsRootNodesAcrossRepeatedHideAndShow() =
        runRobolectricComposeUiTest {
            val shell = Shell()
            openActivityThenSearch(shell)
            repeat(3) { round ->
                shell.activityHidden = if (round % 2 == 0) listOf("list") else listOf("list", "detail")
                shell.activityShown = shell.activityHidden
                waitForIdle()
                select(shell, "activity")
                val gone = if (round % 2 == 0) listOf("detail") else emptyList()
                assertShown(shell, "activity", live = shell.activityShown, gone = gone)
                select(shell, "search")
            }
        }
}

/** Records [tag] in [log] when the node is measured or placed while detached (shared by the placement gate tests). */
internal fun Modifier.attachProbe(tag: String, log: MutableList<String>): Modifier =
    this.then(AttachProbeElement(tag, log))

private data class AttachProbeElement(
    val tag: String,
    val log: MutableList<String>,
) : ModifierNodeElement<AttachProbeNode>() {
    override fun create() = AttachProbeNode(tag, log)

    override fun update(node: AttachProbeNode) {
        node.tag = tag
        node.log = log
    }
}

private class AttachProbeNode(var tag: String, var log: MutableList<String>) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        if (!isAttached) log.add("measure $tag")
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            if (!isAttached) log.add("place $tag")
            placeable.place(0, 0)
        }
    }
}
