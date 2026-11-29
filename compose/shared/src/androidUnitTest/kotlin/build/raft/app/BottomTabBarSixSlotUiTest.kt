package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.shell.AppShellServerTabKey
import build.raft.app.shell.LocalRaftBottomTabLabelFit
import build.raft.app.shell.RaftAppServerTab
import build.raft.app.shell.RaftBottomTabBar
import build.raft.app.shell.RaftBottomTabBarSpec
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftServerMenuModel
import build.raft.designsystem.components.RaftMobileNavDefaults
import build.raft.designsystem.components.RaftMobileNavLabelFit
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.RaftSlotKey
import build.raft.designsystem.components.raftUnreadCountDescription
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Android 6-slot bottom navigation bar contract (`#proj-mobile:#464`, Kirby Design v12 §7):
 * - Uniform row label sizing (`10 / 9.5 / 9sp`) across all 6 slots including the Server tab,
 *   measured from the 5 place labels only (the Server tab truncates on its own).
 * - All-or-nothing icon-only fallback across all 6 slots when any place label overflows at `9sp`,
 *   preserving TalkBack semantics, selection highlight, and tab activation.
 * - Unchanged default behavior on `<= 5` slot bars.
 * - Count badge anchors cleanly to narrowed pill edges in both labeled and icon-only modes while
 *   keeping exact `35dp` placement on full `56dp` pills.
 */
@OptIn(ExperimentalTestApi::class)
// Real text measurement: Robolectric's legacy graphics mode measures glyphs with near-zero width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h600dp-xxhdpi")
class BottomTabBarSixSlotUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val labelSlotMatcher = SemanticsMatcher.expectValue(RaftSlotKey, "mobile-nav-item-label")
    private val tabItemSlotMatcher = SemanticsMatcher.expectValue(RaftSlotKey, "mobile-nav-item")
    private val serverItemSlotMatcher = SemanticsMatcher.expectValue(RaftSlotKey, "mobile-nav-server-item")

    private fun serverMenuModel(name: String): RaftServerMenuModel {
        val server = RaftServerSwitcherItem(id = "srv-1", name = name, slug = "raft")
        return RaftServerMenuModel(servers = listOf(server), currentServer = server)
    }

    private fun placeTab(
        key: String,
        label: String,
        selected: Boolean = false,
        badgeCount: Int = 0,
    ): RaftBottomTabItemPayload =
        RaftBottomTabItemPayload(
            key = key,
            label = label,
            iconName = RaftLucideIconName.Circle,
            selected = selected,
            badgeCount = badgeCount,
        )

    private fun serverTabPayload(name: String): RaftBottomTabItemPayload =
        RaftBottomTabItemPayload(
            key = AppShellServerTabKey,
            label = name,
            iconName = RaftLucideIconName.Server,
            opensPanel = true,
        )

    private fun SemanticsNode.renderedFontSizeSp(): Float {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().layoutInput.style.fontSize.value
    }

    @Test
    fun sixSlotBarUsesUniformFontSizeAcrossAllSixTabsIncludingServerTab() =
        runRobolectricComposeUiTest {
            val model = serverMenuModel("Botiverse Engineering Headquarters")
            val popoverState = RaftMobileNavServerPopoverState()
            var serverObservedFit: RaftMobileNavLabelFit? = null
            val items =
                listOf(
                    placeTab("home", "Home", selected = true),
                    placeTab("tasks", "Tasks"),
                    placeTab("search", "Search"),
                    placeTab("apps", "Apps"),
                    placeTab("chat", "Chat"),
                    serverTabPayload(model.currentServer.name),
                )

            setContent {
                RaftDesignSystemTheme {
                    Box(Modifier.width(412.dp)) {
                        RaftBottomTabBar(
                            items = items,
                            onSelect = {},
                            modifier = Modifier.fillMaxWidth(),
                            serverTab = { tabModifier ->
                                serverObservedFit = LocalRaftBottomTabLabelFit.current
                                RaftAppServerTab(
                                    model = model,
                                    state = popoverState,
                                    onPick = {},
                                    modifier = tabModifier,
                                )
                            },
                        )
                    }
                }
            }

            waitForIdle()
            val textFit = assertIs<RaftMobileNavLabelFit.Text>(serverObservedFit)
            assertTrue(textFit.showLabel)
            assertTrue(
                textFit.fontSize.value in RaftMobileNavDefaults.LabelMinFontSize.value..RaftMobileNavDefaults.LabelFontSize.value,
                "Expected uniform font size in 9..10sp, got ${textFit.fontSize}",
            )

            // All 6 tabs (5 places + Server) render labels; long server name never hides or shrinks place tabs.
            assertEquals(6, onAllNodes(labelSlotMatcher, useUnmergedTree = true).fetchSemanticsNodes().size)
            val placeFontSizes =
                listOf("Home", "Tasks", "Search", "Apps", "Chat").map { label ->
                    onNodeWithText(label, useUnmergedTree = true)
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                        .renderedFontSizeSp()
                }
            placeFontSizes.forEach { fontSize ->
                assertEquals(
                    textFit.fontSize.value,
                    fontSize,
                    0.05f,
                    "Every place tab must share the uniform row font size ${textFit.fontSize}",
                )
            }
        }

    @Test
    fun sixSlotNarrowBarSwitchesAllSixTabsIncludingServerToIconOnlyPreservingSemanticsAndSelection() =
        runRobolectricComposeUiTest {
            val model = serverMenuModel("Botiverse")
            val popoverState = RaftMobileNavServerPopoverState()
            var serverObservedFit: RaftMobileNavLabelFit? = null
            val selectedKeys = mutableListOf<String>()
            val items =
                listOf(
                    placeTab("home", "Home", selected = true),
                    placeTab("tasks", "Tasks"),
                    placeTab("search", "Search"),
                    placeTab("apps", "Apps"),
                    placeTab("notifications", "Notifications"),
                    serverTabPayload(model.currentServer.name),
                )

            setContent {
                RaftDesignSystemTheme {
                    Box(Modifier.width(320.dp)) {
                        RaftBottomTabBar(
                            items = items,
                            onSelect = { selectedKeys += it },
                            modifier = Modifier.fillMaxWidth(),
                            serverTab = { tabModifier ->
                                serverObservedFit = LocalRaftBottomTabLabelFit.current
                                RaftAppServerTab(
                                    model = model,
                                    state = popoverState,
                                    onPick = {},
                                    modifier = tabModifier,
                                )
                            },
                        )
                    }
                }
            }

            waitForIdle()
            assertEquals(RaftMobileNavLabelFit.IconOnly, serverObservedFit)
            // All-or-nothing: ZERO labels across all 6 tabs (including Server tab!).
            assertEquals(0, onAllNodes(labelSlotMatcher, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Home", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Notifications", useUnmergedTree = true).fetchSemanticsNodes().size)

            // Selected highlight and TalkBack contentDescription stay intact on every place tab and Server tab.
            val placeTabNodes = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes()
            assertEquals(5, placeTabNodes.size)
            assertEquals(true, placeTabNodes[0].config.getOrNull(SemanticsProperties.Selected))
            listOf("Home", "Tasks", "Search", "Apps", "Notifications").forEachIndexed { index, expectedLabel ->
                val descriptions = placeTabNodes[index].config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                assertTrue(
                    expectedLabel in descriptions,
                    "Expected TalkBack label '$expectedLabel' on icon-only tab $index, got $descriptions",
                )
            }
            val serverNode = onAllNodes(serverItemSlotMatcher, useUnmergedTree = true).fetchSemanticsNodes().single()
            val serverDescriptions = serverNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            assertTrue(
                serverDescriptions.any { it.contains("Botiverse") },
                "Expected Server tab TalkBack description to preserve server name, got $serverDescriptions",
            )

            // Icon-only tabs remain clickable by their accessible label.
            onNodeWithContentDescription("Tasks").performClick()
            waitForIdle()
            assertEquals(listOf("tasks"), selectedKeys)
        }

    @Test
    fun fiveSlotBarKeepsDefaultLabeledBehaviorEvenAtNarrowWidthWithLongLabel() =
        runRobolectricComposeUiTest {
            val model = serverMenuModel("Botiverse")
            val popoverState = RaftMobileNavServerPopoverState()
            var serverObservedFit: RaftMobileNavLabelFit? = RaftMobileNavLabelFit.IconOnly
            val items =
                listOf(
                    placeTab("home", "Home", selected = true),
                    placeTab("tasks", "Tasks"),
                    placeTab("search", "Search"),
                    placeTab("notifications", "Notifications"),
                    serverTabPayload(model.currentServer.name),
                )

            setContent {
                RaftDesignSystemTheme {
                    Box(Modifier.width(320.dp)) {
                        RaftBottomTabBar(
                            items = items,
                            onSelect = {},
                            modifier = Modifier.fillMaxWidth(),
                            serverTab = { tabModifier ->
                                serverObservedFit = LocalRaftBottomTabLabelFit.current
                                RaftAppServerTab(
                                    model = model,
                                    state = popoverState,
                                    onPick = {},
                                    modifier = tabModifier,
                                )
                            },
                        )
                    }
                }
            }

            waitForIdle()
            assertNull(serverObservedFit)
            assertEquals(5, onAllNodes(labelSlotMatcher, useUnmergedTree = true).fetchSemanticsNodes().size)
            onNodeWithText("Home", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Notifications", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun sixSlotNarrowPillAnchorsCountBadgeToPillRightEdgeInBothLabeledAndIconOnlyModes() =
        runRobolectricComposeUiTest {
            val model = serverMenuModel("Raft")
            val fiveTabItems =
                listOf(
                    placeTab("home", "Home", selected = true),
                    placeTab("activity", "Activity", badgeCount = 3),
                    placeTab("tasks", "Tasks"),
                    placeTab("search", "Search"),
                    serverTabPayload("Raft"),
                )
            val sixTabLabeledItems =
                listOf(
                    placeTab("home", "A", selected = true),
                    placeTab("activity", "B", badgeCount = 7),
                    placeTab("tasks", "C"),
                    placeTab("search", "D"),
                    placeTab("apps", "E"),
                    serverTabPayload("Raft"),
                )
            val sixTabIconOnlyItems =
                listOf(
                    placeTab("home", "Home", selected = true),
                    placeTab("activity", "Activity", badgeCount = 9),
                    placeTab("tasks", "Tasks"),
                    placeTab("search", "Search"),
                    placeTab("notifications", "Notifications"),
                    serverTabPayload("Raft"),
                )
            var labeledSixFit: RaftMobileNavLabelFit? = null
            var iconOnlySixFit: RaftMobileNavLabelFit? = null
            val stateA = RaftMobileNavServerPopoverState()
            val stateB = RaftMobileNavServerPopoverState()
            val stateC = RaftMobileNavServerPopoverState()

            setContent {
                RaftDesignSystemTheme {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        // Bar A: 5 tabs on 412dp (full 56dp pill).
                        Box(Modifier.width(412.dp)) {
                            RaftBottomTabBar(
                                items = fiveTabItems,
                                onSelect = {},
                                modifier = Modifier.fillMaxWidth(),
                                serverTab = { tabModifier ->
                                    RaftAppServerTab(
                                        model = model,
                                        state = stateA,
                                        onPick = {},
                                        modifier = tabModifier,
                                    )
                                },
                            )
                        }
                        // Bar B: 6 tabs on 320dp (narrowed ~46.7dp pill) with labels shown.
                        Box(Modifier.width(320.dp)) {
                            RaftBottomTabBar(
                                items = sixTabLabeledItems,
                                onSelect = {},
                                modifier = Modifier.fillMaxWidth(),
                                serverTab = { tabModifier ->
                                    labeledSixFit = LocalRaftBottomTabLabelFit.current
                                    RaftAppServerTab(
                                        model = model,
                                        state = stateB,
                                        onPick = {},
                                        modifier = tabModifier,
                                    )
                                },
                            )
                        }
                        // Bar C: 6 tabs on 320dp (narrowed ~46.7dp pill) in icon-only mode.
                        Box(Modifier.width(320.dp)) {
                            RaftBottomTabBar(
                                items = sixTabIconOnlyItems,
                                onSelect = {},
                                modifier = Modifier.fillMaxWidth(),
                                serverTab = { tabModifier ->
                                    iconOnlySixFit = LocalRaftBottomTabLabelFit.current
                                    RaftAppServerTab(
                                        model = model,
                                        state = stateC,
                                        onPick = {},
                                        modifier = tabModifier,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            waitForIdle()
            assertIs<RaftMobileNavLabelFit.Text>(labeledSixFit)
            assertEquals(RaftMobileNavLabelFit.IconOnly, iconOnlySixFit)

            // Tab 2 in each bar (indices: Bar A = 0..3 -> [1], Bar B = 4..8 -> [5], Bar C = 9..13 -> [10]).
            val allPlaceTabs = onAllNodes(tabItemSlotMatcher, useUnmergedTree = true)
            val tabABounds = allPlaceTabs[1].getUnclippedBoundsInRoot()
            val tabBBounds = allPlaceTabs[5].getUnclippedBoundsInRoot()
            val tabCBounds = allPlaceTabs[10].getUnclippedBoundsInRoot()

            val badgeABounds =
                onNodeWithContentDescription(raftUnreadCountDescription(3), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val badgeBBounds =
                onNodeWithContentDescription(raftUnreadCountDescription(7), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val badgeCBounds =
                onNodeWithContentDescription(raftUnreadCountDescription(9), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()

            // Bar A (full 56dp pill): exact 35dp offset from pill left edge preserved.
            val pillALeft = tabABounds.left + (tabABounds.width - RaftBottomTabBarSpec.PillWidth) / 2
            assertEquals(
                RaftBottomTabBarSpec.BadgeOffsetX.value,
                (badgeABounds.left - pillALeft).value,
                1.5f,
                "5-tab full pill badge must keep exact 35dp offset (badge=$badgeABounds, tab=$tabABounds)",
            )

            // Bar B (narrowed 6-slot labeled pill): badge shifts left so it stays strictly inside its cell.
            assertTrue(
                badgeBBounds.left >= tabBBounds.left && badgeBBounds.right <= tabBBounds.right + 0.5.dp,
                "Narrow 6-slot labeled badge must stay inside its tab cell (badge=$badgeBBounds, tab=$tabBBounds)",
            )
            val pillBLeft = tabBBounds.left + RaftMobileNavDefaults.PillInset
            assertTrue(
                (badgeBBounds.left - pillBLeft) < RaftBottomTabBarSpec.BadgeOffsetX - 5.dp,
                "Narrow 6-slot badge must shift left relative to full 56dp pill offset (offset=${badgeBBounds.left - pillBLeft})",
            )

            // Bar C (narrowed 6-slot icon-only pill): same horizontal inset as Bar B, shifted down with centered pill.
            assertTrue(
                badgeCBounds.left >= tabCBounds.left && badgeCBounds.right <= tabCBounds.right + 0.5.dp,
                "Narrow 6-slot icon-only badge must stay inside its tab cell (badge=$badgeCBounds, tab=$tabCBounds)",
            )
            assertTrue(
                abs((badgeCBounds.left - tabCBounds.left).value - (badgeBBounds.left - tabBBounds.left).value) <= 1.5f,
                "Icon-only badge must keep same horizontal pill alignment as labeled 6-slot badge",
            )
            assertTrue(
                (badgeCBounds.top - tabCBounds.top) > (badgeBBounds.top - tabBBounds.top) + 4.dp,
                "Icon-only badge must move down with vertically centered pill (labeledTop=${badgeBBounds.top - tabBBounds.top}, iconOnlyTop=${badgeCBounds.top - tabCBounds.top})",
            )
        }
}
