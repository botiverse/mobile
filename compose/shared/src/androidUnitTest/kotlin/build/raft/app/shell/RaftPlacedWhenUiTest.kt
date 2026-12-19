package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import build.raft.app.runRobolectricComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The placement gate of the kept-alive hosts ([RaftChildPage], [AppShellTabFadeThroughStack]):
 * iOS 1.41.1 crashed with "LayoutNode should be attached to an owner" when a page flipped
 * active -> placed (a thread notification tap after ~100 s in the background) and its host Box,
 * relaid out for placement only, placed a child from its cached MeasureResult that had already been
 * detached. [raftPlacedWhen] reads the flag in measure, so a flip rebuilds the host's MeasureResult.
 *
 * These drive a host Box with each gate through child removal in the same frame as the flip (and
 * the variants: removed while unplaced then placed, removed while placed then unplaced+replaced,
 * the host itself only replaced by its parent in that frame) and check nothing throws and only the
 * live children are placed. [legacyPlacementOnlyGate] is the pre-fix modifier, kept to show
 * whether the JVM reproduces the crash.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class RaftPlacedWhenUiTest {
    private class Host(placed: Boolean) {
        var placed by mutableStateOf(placed)
        var children by mutableStateOf(listOf("a", "b"))
        /** Shifted by the host's parent in placement only: the host is then just replace()d. */
        var parentOffset by mutableIntStateOf(0)
        var innerMeasures = 0
        var contentCompositions = 0
    }

    private enum class Gate { Fixed, Legacy }

    private fun Modifier.gate(gate: Gate, placed: () -> Boolean): Modifier =
        when (gate) {
            Gate.Fixed -> raftPlacedWhen(placed)
            Gate.Legacy -> legacyPlacementOnlyGate(placed)
        }

    @Composable
    private fun GatedHost(host: Host, gate: Gate) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .offset { IntOffset(host.parentOffset, 0) }
                    .fillMaxSize()
                    .gate(gate) { host.placed }
                    .layout { measurable, constraints ->
                        // Inside the gate: runs only when the host node is measured again.
                        host.innerMeasures++
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
            ) {
                host.contentCompositions++
                host.children.forEach { child ->
                    key(child) { Box(Modifier.fillMaxSize().testTag(child)) }
                }
            }
        }
    }

    private fun ComposeUiTest.launch(host: Host, gate: Gate) {
        setContent { GatedHost(host, gate) }
        waitForIdle()
    }

    private fun ComposeUiTest.assertOnly(placed: Boolean, vararg live: String) {
        live.forEach { tag ->
            if (placed) {
                onNodeWithTag(tag).assertIsDisplayed()
            } else {
                // An unplaced node may or may not be in the semantics tree; it must not be placed.
                val nodes = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
                assertTrue(nodes.none { it.layoutInfo.isPlaced }, "$tag is not placed")
            }
        }
        listOf("a", "b").filterNot { it in live }.forEach {
            onAllNodesWithTag(it, useUnmergedTree = true).assertCountEquals(0)
        }
    }

    private fun removedInTheFlipFrame(gate: Gate) =
        runRobolectricComposeUiTest {
            val host = Host(placed = false)
            launch(host, gate)
            Snapshot.withMutableSnapshot {
                host.children = listOf("a")
                host.placed = true
            }
            waitForIdle()
            assertOnly(placed = true, "a")
        }

    private fun removedWhileUnplacedThenPlaced(gate: Gate) =
        runRobolectricComposeUiTest {
            val host = Host(placed = false)
            launch(host, gate)
            host.children = listOf("a")
            waitForIdle()
            host.placed = true
            waitForIdle()
            assertOnly(placed = true, "a")
        }

    private fun removedAndUnplacedThenPlacedAgain(gate: Gate) =
        runRobolectricComposeUiTest {
            val host = Host(placed = true)
            launch(host, gate)
            Snapshot.withMutableSnapshot {
                host.children = listOf("a")
                host.placed = false
            }
            waitForIdle()
            assertOnly(placed = false, "a")
            host.placed = true
            waitForIdle()
            assertOnly(placed = true, "a")
        }

    private fun removedWhileTheHostIsOnlyReplaced(gate: Gate) =
        runRobolectricComposeUiTest {
            val host = Host(placed = false)
            launch(host, gate)
            mainClock.autoAdvance = false
            Snapshot.withMutableSnapshot {
                host.children = listOf("b")
                host.parentOffset = 1
                host.placed = true
            }
            mainClock.advanceTimeByFrame()
            Snapshot.withMutableSnapshot {
                host.children = listOf("a", "b")
                host.parentOffset = 0
                host.placed = false
            }
            mainClock.advanceTimeByFrame()
            Snapshot.withMutableSnapshot {
                host.children = listOf("a")
                host.parentOffset = 2
                host.placed = true
            }
            mainClock.advanceTimeByFrame()
            mainClock.autoAdvance = true
            waitForIdle()
            assertOnly(placed = true, "a")
        }

    @Test fun fixedGateRemovedInTheFlipFrame() = removedInTheFlipFrame(Gate.Fixed)

    @Test fun fixedGateRemovedWhileUnplacedThenPlaced() = removedWhileUnplacedThenPlaced(Gate.Fixed)

    @Test fun fixedGateRemovedAndUnplacedThenPlacedAgain() = removedAndUnplacedThenPlacedAgain(Gate.Fixed)

    @Test fun fixedGateRemovedWhileTheHostIsOnlyReplaced() = removedWhileTheHostIsOnlyReplaced(Gate.Fixed)

    @Test fun legacyGateRemovedInTheFlipFrame() = removedInTheFlipFrame(Gate.Legacy)

    @Test fun legacyGateRemovedWhileUnplacedThenPlaced() = removedWhileUnplacedThenPlaced(Gate.Legacy)

    @Test fun legacyGateRemovedAndUnplacedThenPlacedAgain() = removedAndUnplacedThenPlacedAgain(Gate.Legacy)

    @Test fun legacyGateRemovedWhileTheHostIsOnlyReplaced() = removedWhileTheHostIsOnlyReplaced(Gate.Legacy)

    /** The guard itself: a flip measures the host once more and recomposes nothing. */
    @Test
    fun aFlipRemeasuresTheHostOnceWithoutRecomposingItsContent() =
        runRobolectricComposeUiTest {
            val host = Host(placed = false)
            launch(host, Gate.Fixed)
            assertOnly(placed = false, "a", "b")
            val measures = host.innerMeasures
            val compositions = host.contentCompositions

            host.placed = true
            waitForIdle()
            assertOnly(placed = true, "a", "b")
            assertEquals(measures + 1, host.innerMeasures, "placed flip remeasures the host once")

            host.placed = false
            waitForIdle()
            assertOnly(placed = false, "a", "b")
            assertEquals(measures + 2, host.innerMeasures, "unplaced flip remeasures the host once")
            assertEquals(compositions, host.contentCompositions, "a flip recomposes no content")
        }

    /** The pre-fix gate re-ran placement only: a flip never reached the host's measure. */
    @Test
    fun theLegacyGateFlipDidNotRemeasureTheHost() =
        runRobolectricComposeUiTest {
            val host = Host(placed = false)
            launch(host, Gate.Legacy)
            val measures = host.innerMeasures
            host.placed = true
            waitForIdle()
            assertOnly(placed = true, "a", "b")
            assertEquals(measures, host.innerMeasures)
        }
}

/** The modifier RaftChildPage and AppShellTabFadeThroughStack used before [raftPlacedWhen]. */
private fun Modifier.legacyPlacementOnlyGate(placed: () -> Boolean): Modifier =
    this.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            if (placed()) placeable.place(0, 0)
        }
    }
