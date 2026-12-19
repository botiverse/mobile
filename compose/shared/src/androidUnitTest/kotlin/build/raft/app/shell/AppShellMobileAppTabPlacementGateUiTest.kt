package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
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
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.runRobolectricComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The two kept-alive layers of the top-level App tabs gate their content with [raftPlacedWhen]
 * (the placement-only gate class behind iOS d18064e4 / 66b84b7c, "LayoutNode should be attached to
 * an owner"): [AppShellBuiltInContentLayer] (the built-in tabs while an App tab is shown) and each
 * App tab slot of [AppShellMobileAppTabHostContent] (a kept slot that is not the active one).
 *
 * Each drives the real layer through its content dropping a root node while hidden, or in the very
 * frame it is shown again, and checks nothing throws, only live nodes are placed, the hidden layer
 * stays unplaced and no detached node is measured or placed ([attachProbe]). As in
 * [AppShellKeptAliveTabReshowUiTest], the JVM does not reproduce the iOS throw, so for the built-in
 * layer (whose [AppShellBuiltInContentLayer] `modifier` lands on the gated node) the guard itself is
 * pinned too: showing it again measures the gated node again, it is not just re-placed. A slot's
 * gated node takes no outside modifier, so the slot tests cover the scenario only.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class AppShellMobileAppTabPlacementGateUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val detachedLayout = mutableListOf<String>()

    // ---- AppShellBuiltInContentLayer ----

    private class BuiltIn {
        var visible by mutableStateOf(true)
        var roots by mutableStateOf(listOf("list", "detail"))
        var layerMeasures = 0
    }

    private fun ComposeUiTest.launchBuiltIn(layer: BuiltIn) {
        // On the layer's own (gated) node: runs only when that node is measured again.
        val countMeasures =
            Modifier.layout { measurable, constraints ->
                layer.layerMeasures++
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
        setContent {
            AppShellBuiltInContentLayer(visible = layer.visible, modifier = countMeasures) {
                layer.roots.forEach { root ->
                    key(root) {
                        Box(Modifier.fillMaxSize().attachProbe("builtin:$root", detachedLayout).testTag("builtin:$root"))
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.assertBuiltIn(visible: Boolean, live: List<String>, gone: List<String>) {
        live.forEach { root ->
            if (visible) {
                onNodeWithTag("builtin:$root").assertIsDisplayed()
            } else {
                val nodes = onAllNodesWithTag("builtin:$root", useUnmergedTree = true).fetchSemanticsNodes()
                assertTrue(nodes.none { it.layoutInfo.isPlaced }, "builtin:$root is hidden (not placed)")
            }
        }
        gone.forEach { onAllNodesWithTag("builtin:$it", useUnmergedTree = true).assertCountEquals(0) }
        assertEquals(emptyList<String>(), detachedLayout, "no detached node was measured or placed")
    }

    @Test
    fun builtInLayerDropsARootNodeWhileHiddenThenIsShownAgain() =
        runRobolectricComposeUiTest {
            val layer = BuiltIn()
            launchBuiltIn(layer)
            layer.visible = false
            waitForIdle()
            assertBuiltIn(visible = false, live = listOf("list", "detail"), gone = emptyList())
            layer.roots = listOf("list")
            waitForIdle()
            val measuresBefore = layer.layerMeasures

            layer.visible = true
            waitForIdle()

            assertBuiltIn(visible = true, live = listOf("list"), gone = listOf("detail"))
            assertTrue(layer.layerMeasures > measuresBefore, "showing the layer measures its gated node again")
        }

    @Test
    fun builtInLayerDropsARootNodeOnTheFrameItIsShownAgain() =
        runRobolectricComposeUiTest {
            val layer = BuiltIn()
            launchBuiltIn(layer)
            repeat(2) {
                layer.visible = false
                layer.roots = listOf("list", "detail")
                waitForIdle()
                assertBuiltIn(visible = false, live = listOf("list", "detail"), gone = emptyList())

                Snapshot.withMutableSnapshot {
                    layer.roots = listOf("list")
                    layer.visible = true
                }
                waitForIdle()
                assertBuiltIn(visible = true, live = listOf("list"), gone = listOf("detail"))
            }
        }

    // ---- AppShellMobileAppTabHostContent slots ----

    private val stamp = RaftRailPlaceApp("11111111-1111-4111-8111-111111111111", "Stamp", null, "https://stamp.build/app")
    private val vault = RaftRailPlaceApp("22222222-2222-4222-8222-222222222222", "Vault", null, "https://vault.raft.build")

    private class Tabs {
        val controller = AppShellMobileAppTabController(registerEntryToken = { _, _ -> "tok" }, releaseEntryToken = { _, _ -> })
        /** A slot's root nodes, by place key, while it is inactive / while it is the active slot. */
        val hiddenRoots = mutableStateMapOf<String, List<String>>()
        val shownRoots = mutableStateMapOf<String, List<String>>()
    }

    private fun ComposeUiTest.launchTabs(tabs: Tabs) {
        setContent {
            AppShellMobileAppTabHostContent(controller = tabs.controller, onGoToApps = {}) { slot, active, _, _, _ ->
                val roots =
                    (if (active) tabs.shownRoots[slot.placeKey] else tabs.hiddenRoots[slot.placeKey])
                        ?: listOf("list", "detail")
                roots.forEach { root ->
                    key(root) {
                        val tag = "${slot.placeKey}:$root"
                        Box(Modifier.fillMaxSize().attachProbe(tag, detachedLayout).testTag(tag))
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.open(tabs: Tabs, app: RaftRailPlaceApp) {
        runOnIdle { tabs.controller.openOrActivate("srv-1", app) }
        waitForIdle()
    }

    private fun ComposeUiTest.assertActive(tabs: Tabs, placeKey: String, live: List<String>, gone: List<String>) {
        assertEquals(placeKey, tabs.controller.state.activePlaceKey)
        live.forEach { onNodeWithTag("$placeKey:$it").assertIsDisplayed() }
        gone.forEach { onAllNodesWithTag("$placeKey:$it", useUnmergedTree = true).assertCountEquals(0) }
        tabs.controller.state.keptTabs.filter { it.placeKey != placeKey }.forEach { other ->
            val nodes = onAllNodesWithTag("${other.placeKey}:list", useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(nodes.none { it.layoutInfo.isPlaced }, "${other.placeKey} is hidden (not placed)")
        }
        assertEquals(emptyList<String>(), detachedLayout, "no detached node was measured or placed")
    }

    @Test
    fun appTabSlotDropsARootNodeWhileHiddenThenIsShownAgain() =
        runRobolectricComposeUiTest {
            val tabs = Tabs()
            val stampKey = "app:${stamp.clientId}"
            launchTabs(tabs)
            open(tabs, stamp)
            assertActive(tabs, stampKey, live = listOf("list", "detail"), gone = emptyList())
            open(tabs, vault)
            tabs.hiddenRoots[stampKey] = listOf("list")
            tabs.shownRoots[stampKey] = listOf("list")
            waitForIdle()

            open(tabs, stamp)

            assertActive(tabs, stampKey, live = listOf("list"), gone = listOf("detail"))
        }

    @Test
    fun appTabSlotDropsARootNodeOnTheFrameItIsShownAgain() =
        runRobolectricComposeUiTest {
            val tabs = Tabs()
            val stampKey = "app:${stamp.clientId}"
            val vaultKey = "app:${vault.clientId}"
            // Hidden: list + detail; shown: list only, so the drop lands in the re-show frame itself.
            tabs.shownRoots[stampKey] = listOf("list")
            tabs.shownRoots[vaultKey] = listOf("list")
            launchTabs(tabs)
            open(tabs, stamp)
            open(tabs, vault)
            assertActive(tabs, vaultKey, live = listOf("list"), gone = listOf("detail"))

            repeat(2) {
                open(tabs, stamp)
                assertActive(tabs, stampKey, live = listOf("list"), gone = listOf("detail"))
                open(tabs, vault)
                assertActive(tabs, vaultKey, live = listOf("list"), gone = listOf("detail"))
            }

            // Back to a built-in tab (no slot active) and into Stamp again.
            runOnIdle { tabs.controller.deactivateToBuiltInTab() }
            waitForIdle()
            open(tabs, stamp)
            assertActive(tabs, stampKey, live = listOf("list"), gone = listOf("detail"))
        }
}
