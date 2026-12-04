package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.MobilePlacesDataSource
import build.raft.app.data.MobilePlacesPatchField
import build.raft.app.data.MobilePlacesSaveWireResult
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftMobilePlacesSnapshot
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.SharedMobileRailPlacesStore
import build.raft.app.data.parseRaftMobilePlacesBody
import build.raft.app.shell.AppShellPhoneAndroidMaxPlaceTabs
import build.raft.app.shell.AppShellPhoneDefaultPlaceTabs
import build.raft.app.shell.AppShellPhoneMaxPlaceTabs
import build.raft.app.shell.AppShellServerTabKey
import build.raft.app.shell.MobilePhoneTabCountStore
import build.raft.app.shell.RaftAppServerMenuOverlay
import build.raft.app.shell.RaftBottomTabBar
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftMobilePlacesPopoverTags
import build.raft.app.shell.RaftServerMenuAnchor
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.shell.RaftServerMenuMobilePlacesConfig
import build.raft.app.shell.RaftServerMenuModel
import build.raft.app.shell.RaftServerMenuPick
import build.raft.app.shell.appShellDynamicPhoneTabKeys
import build.raft.app.shell.appShellMobileServerMenuEntries
import build.raft.app.shell.commitMobilePlacesEdit
import build.raft.app.shell.raftServerMenuEntriesFor
import build.raft.app.shell.reconcileLocalMobilePhoneTabCountFromSnapshot
import build.raft.app.shell.resolveEffectiveMobilePhoneTabCount
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MobilePlacesServerPopoverUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val servers =
        listOf(
            RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
            RaftServerSwitcherItem(id = "s2", name = "Acme Labs", slug = "acme", activityUnreadCount = 2L),
        )

    private val model =
        RaftServerMenuModel(
            servers = servers,
            currentServer = servers.first(),
            attentionEntries = setOf(RaftServerMenuEntry.Computers),
        )

    @Test
    fun v9LayoutShowsActionRowsInOrderOmitsMoreHeaderAndSettingsFromGridAndLongPressEntersEdit() =
        runRobolectricComposeUiTest {
            val pickedMenu = mutableListOf<RaftServerMenuPick>()
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                )
            val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)
            val modelWithSettingsAttention =
                model.copy(attentionEntries = setOf(RaftServerMenuEntry.Computers, RaftServerMenuEntry.Settings))

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = modelWithSettingsAttention,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = { pickedMenu += it },
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = {},
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // No Recently used section: the popover starts with the server list.
            assertEquals(0, onAllNodesWithText("Recently used", useUnmergedTree = true).fetchSemanticsNodes().size)
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val actionGroupBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.ACTION_GROUP, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val placesGridBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()

            assertTrue(
                serverListBounds.bottom < actionGroupBounds.top,
                "Expected server list above action rows, got serverList=$serverListBounds actionGroup=$actionGroupBounds",
            )
            assertTrue(
                actionGroupBounds.bottom < placesGridBounds.top,
                "Expected action rows above places grid, got actionGroup=$actionGroupBounds placesGrid=$placesGridBounds",
            )

            // No "More" header above the places grid in v9.
            assertEquals(0, onAllNodesWithText("More", useUnmergedTree = true).fetchSemanticsNodes().size)

            // Action rows appear in exact v9 order: Switch/create -> Invite human -> Edit navigation bar -> Settings.
            val switchBounds = onNodeWithText("Switch or create server").assertIsDisplayed().getUnclippedBoundsInRoot()
            val inviteBounds = onNodeWithText("Invite human").assertIsDisplayed().getUnclippedBoundsInRoot()
            val editRowBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val settingsRowBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SETTINGS_ACTION_ROW, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            assertTrue(switchBounds.bottom <= inviteBounds.top, "Switch/create must precede Invite human")
            assertTrue(inviteBounds.bottom <= editRowBounds.top, "Invite human must precede Edit navigation bar")
            assertTrue(editRowBounds.bottom <= settingsRowBounds.top, "Edit navigation bar must precede Settings")
            assertTrue(
                settingsRowBounds.bottom <= actionGroupBounds.bottom + 1.dp && settingsRowBounds.bottom < placesGridBounds.top,
                "Settings must live inside action rows above the places grid, not inside the grid",
            )

            // Settings appears exactly once (only in action rows, never duplicated in the places grid) and keeps its attention dot.
            assertEquals(1, onAllNodesWithText("Settings", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertTrue(
                onAllNodesWithContentDescription("Needs attention", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty(),
                "Expected attention dot indicator on Settings action row",
            )

            // Tapping Settings action row opens Settings.
            onNodeWithTag(RaftMobilePlacesPopoverTags.SETTINGS_ACTION_ROW, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf<RaftServerMenuPick>(RaftServerMenuPick.Page(RaftServerMenuEntry.Settings)), pickedMenu)

            // Long-pressing any place tile in the places grid still enters Edit navigation bar mode.
            onNodeWithContentDescription("Artifacts").performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun editModeShrinksDownToOneWithoutBackfillDisablesMinusAtOneAndOmitsSettingsTile() =
        runRobolectricComposeUiTest {
            var places by mutableStateOf(RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn))
            var placeTabCount by mutableStateOf(AppShellPhoneDefaultPlaceTabs)
            val savedOrders = mutableListOf<List<String>>()
            var resetCount = 0
            val state = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = places,
                        artifactsEnabled = true,
                        isGuest = false,
                        maxPlaceTabs = placeTabCount,
                    )
                val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = placeTabCount,
                                        onSaveOrder = { next ->
                                            savedOrders += next
                                            places = next.map(RaftRailPlace::builtIn)
                                        },
                                        onSaveTabCount = { nextCount ->
                                            placeTabCount = nextCount
                                        },
                                        onResetToDefault = {
                                            resetCount += 1
                                            placeTabCount = AppShellPhoneDefaultPlaceTabs
                                            places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
                                        },
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Enter Edit mode via "Edit navigation bar" action row.
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            // Design v11: only section headings ("Tab bar", "More") plus Reset and Done — zero side notes or bottom drag hint.
            onNodeWithText("Tab bar", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("More", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_RESET_BUTTON, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DONE_BUTTON, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(
                0,
                onAllNodesWithText("Up to 4", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            assertEquals(
                0,
                onAllNodesWithText("In this order", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            assertEquals(
                0,
                onAllNodesWithText("Drag to reorder", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            assertEquals(
                0,
                onAllNodesWithText("Settings stays last", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            // Settings is no longer in the Edit navigation bar grid at all.
            assertEquals(0, onAllNodesWithText("Settings", useUnmergedTree = true).fetchSemanticsNodes().size)
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Tap − on Home ("chat") at default 4 tabs: moves chat to front of More and shrinks to 3 (NO backfill!).
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("chat"), useUnmergedTree = true)
                .assertIsEnabled()
                .performClick()
            waitForIdle()
            assertEquals(3, placeTabCount)
            assertEquals(
                listOf("activity", "tasks", "search", "chat", "artifacts", "members", "computers", "apps"),
                savedOrders.last(),
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("chat"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Shrink 3 -> 2 -> 1 without auto-backfill.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("search"), useUnmergedTree = true)
                .assertIsEnabled()
                .performClick()
            waitForIdle()
            assertEquals(2, placeTabCount)

            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("activity"), useUnmergedTree = true)
                .assertIsEnabled()
                .performClick()
            waitForIdle()
            assertEquals(1, placeTabCount)
            assertEquals(
                listOf("tasks", "activity", "search", "chat", "artifacts", "members", "computers", "apps"),
                savedOrders.last(),
            )
            // At 1 tab remaining, − is disabled so at least 1 place always stays on the tab bar.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("tasks"), useUnmergedTree = true).assertIsNotEnabled()

            // Tapping + grows tab bar back cleanly 1 -> 2 -> 3 -> 4; at max 4, + shifts old 4th tab to More[0] without dropping anything.
            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("chat"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(2, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("tasks"), useUnmergedTree = true).assertIsEnabled()

            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("activity"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, placeTabCount)

            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("search"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(4, placeTabCount)

            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("computers"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(4, placeTabCount)
            assertEquals(
                listOf("tasks", "chat", "activity", "computers", "search", "artifacts", "members", "apps"),
                savedOrders.last(),
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("computers"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // Tap Reset: restores both default order and default 4 place tabs.
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_RESET_BUTTON).performClick()
            waitForIdle()
            assertEquals(1, resetCount)
            assertEquals(4, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Tap Done: returns to normal v9 popover view while keeping popover open.
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DONE_BUTTON).performClick()
            waitForIdle()
            assertTrue(state.open)
            assertEquals(
                0,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun editModeDragShowsLiveInsertionReflowHandlesCrossSectionCancelAndMinOneRefusal() =
        runRobolectricComposeUiTest {
            var places by mutableStateOf(RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn))
            var placeTabCount by mutableStateOf(AppShellPhoneDefaultPlaceTabs)
            val savedOrders = mutableListOf<List<String>>()
            val state = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = places,
                        artifactsEnabled = true,
                        isGuest = false,
                        maxPlaceTabs = placeTabCount,
                    )
                val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = placeTabCount,
                                        initialEditMode = true,
                                        onSaveOrder = { next ->
                                            savedOrders += next
                                            places = next.map(RaftRailPlace::builtIn)
                                        },
                                        onSaveTabCount = { nextCount ->
                                            placeTabCount = nextCount
                                        },
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val chatStartBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val tasksStartBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("tasks"), useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()

            // 1. Within TabBar live reflow: drag "chat" (slot 0) to "tasks" (slot 2) without lifting yet.
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val totalDx = (tasksStartBounds.left - chatStartBounds.left).toPx()
                    moveBy(Offset(12.dp.toPx(), 0f))
                    moveBy(Offset(totalDx - 12.dp.toPx(), 0f))
                }
            waitForIdle()

            // While still held: floating overlay & dashed placeholder are shown, and sibling "activity" slid left to slot 0!
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DRAG_OVERLAY, useUnmergedTree = true).assertIsDisplayed()
            val placeholderBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DROP_PLACEHOLDER, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val activityDuringDrag =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("activity"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            assertTrue(
                abs((activityDuringDrag.left - chatStartBounds.left).value) <= 3f,
                "Expected sibling activity to slide into chat's closed origin slot during drag, got activity=$activityDuringDrag chatStart=$chatStartBounds",
            )
            assertTrue(
                abs((placeholderBounds.left - tasksStartBounds.left).value) <= 3f,
                "Expected dashed placeholder to open at hovered slot 2, got placeholder=$placeholderBounds tasksStart=$tasksStartBounds",
            )

            // Release -> commits into exact vacated slot and clears placeholder & overlay.
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                .performTouchInput { up() }
            waitForIdle()
            assertEquals(
                listOf("activity", "tasks", "chat", "search", "artifacts", "members", "computers", "apps"),
                savedOrders.last(),
            )
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.EDIT_DROP_PLACEHOLDER, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.EDIT_DRAG_OVERLAY, useUnmergedTree = true).fetchSemanticsNodes().size)

            // 2. Drag outside cancel: dragging far outside and releasing restores original order without committing.
            val commitsBeforeCancel = savedOrders.size
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("activity"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    moveBy(Offset(0f, (-16).dp.toPx()))
                    moveBy(Offset(0f, (-220).dp.toPx()))
                    up()
                }
            waitForIdle()
            assertEquals(commitsBeforeCancel, savedOrders.size)

            // 3. Cross-section TabBar -> More drag: shrinks TabBar 4 -> 3 without auto-backfill.
            val searchBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val artifactsBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val dx = (artifactsBounds.left - searchBounds.left).toPx()
                    val dy = (artifactsBounds.top - searchBounds.top).toPx()
                    moveBy(Offset(0f, 12.dp.toPx()))
                    moveBy(Offset(dx, dy - 12.dp.toPx()))
                    up()
                }
            waitForIdle()
            assertEquals(3, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // 4. Cross-section More -> TabBar drag (< max): grows TabBar 3 -> 4.
            val moreSearchBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val tabActivityBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("activity"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val dx = (tabActivityBounds.left - moreSearchBounds.left).toPx()
                    val dy = (tabActivityBounds.top - moreSearchBounds.top).toPx()
                    moveBy(Offset(0f, (-12).dp.toPx()))
                    moveBy(Offset(dx, dy + 12.dp.toPx()))
                    up()
                }
            waitForIdle()
            assertEquals(4, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // 5. Full 4-tab More -> TabBar live drag preview & commit: TabBar stays at 4 slots (never opens a 5th)
            //    and the displaced 4th tab ("chat") visibly slides into More[0] during preview and on commit.
            val fullActivityBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("activity"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val fullArtifactsBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val fullComputersBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("computers"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("computers"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val dx = (fullActivityBounds.left - fullComputersBounds.left).toPx()
                    val dy = (fullActivityBounds.top - fullComputersBounds.top).toPx()
                    moveBy(Offset(0f, (-12).dp.toPx()))
                    moveBy(Offset(dx, dy + 12.dp.toPx()))
                }
            waitForIdle()

            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DRAG_OVERLAY, useUnmergedTree = true).assertIsDisplayed()
            val fullPlaceholderBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_DROP_PLACEHOLDER, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            assertTrue(
                abs((fullPlaceholderBounds.left - fullActivityBounds.left).value) <= 3f,
                "Expected placeholder at TabBar[1] during full 4-tab More->TabBar drag, got placeholder=$fullPlaceholderBounds target=$fullActivityBounds",
            )
            val displacedChatDuringDrag =
                onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("chat"), useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            assertEquals(
                0,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            assertTrue(
                abs((displacedChatDuringDrag.left - fullArtifactsBounds.left).value) <= 3f &&
                    abs((displacedChatDuringDrag.top - fullArtifactsBounds.top).value) <= 3f,
                "Expected displaced 4th tab chat to slide into More[0] during live preview, got chat=$displacedChatDuringDrag more0=$fullArtifactsBounds",
            )

            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("computers"), useUnmergedTree = true)
                .performTouchInput { up() }
            waitForIdle()
            assertEquals(4, placeTabCount)
            assertEquals(
                listOf("search", "computers", "activity", "tasks", "chat", "artifacts", "members", "apps"),
                savedOrders.last(),
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("computers"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("chat"), useUnmergedTree = true).assertIsDisplayed()

            // 6. Min-1 refusal drag: shrink to 1 tab, then drag sole tab down to More -> refused (stays 1 tab).
            placeTabCount = 1
            waitForIdle()
            val soleTabId = savedOrders.last().first()
            val commitsBeforeRefusal = savedOrders.size
            val soleBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile(soleTabId), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val moreGridBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_MORE_GRID, useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile(soleTabId), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val dy = (moreGridBounds.top - soleBounds.top + 20.dp).toPx()
                    moveBy(Offset(0f, 12.dp.toPx()))
                    moveBy(Offset(0f, dy - 12.dp.toPx()))
                    up()
                }
            waitForIdle()
            assertEquals(1, placeTabCount)
            assertEquals(commitsBeforeRefusal, savedOrders.size)
        }

    @Test
    fun serverListCapsAtFiveRowsLeavingRoomForActionsAndPlacesGrid() =
        runRobolectricComposeUiTest {
            val manyServers =
                (1..12).map { index ->
                    RaftServerSwitcherItem(
                        id = "s$index",
                        name = "Server $index",
                        slug = "server-$index",
                        activityUnreadCount = if (index == 2) 3L else 0L,
                    )
                }
            val manyModel =
                RaftServerMenuModel(
                    servers = manyServers,
                    currentServer = manyServers.first(),
                    attentionEntries = emptySet(),
                )
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                )
            val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)
            val state = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = manyModel,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val placesGridBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val listHeight = serverListBounds.height
            assertTrue(
                listHeight in 220.dp..260.dp,
                "Expected server switcher list with 12 servers to cap at ~4.5 rows (~238dp), got $listHeight",
            )
            val row4SlugBounds = onNodeWithText("/server-4", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val row5NameBounds = onNodeWithText("Server 5", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val row5SlugBounds = onNodeWithText("/server-5", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(
                row4SlugBounds.bottom <= serverListBounds.bottom + 0.5.dp,
                "Expected 4th server row fully inside list viewport: row4Slug=$row4SlugBounds list=$serverListBounds",
            )
            assertTrue(
                row5NameBounds.top < serverListBounds.bottom && row5SlugBounds.bottom > serverListBounds.bottom,
                "Expected 5th server row half-clipped as a scroll cue: row5Name=$row5NameBounds row5Slug=$row5SlugBounds list=$serverListBounds",
            )
            assertTrue(
                serverListBounds.bottom < placesGridBounds.top,
                "Expected server list above places grid, got serverList=$serverListBounds placesGrid=$placesGridBounds",
            )
        }

    @Test
    fun guestWithoutArtifactsCanShrinkDownToOneAndDisablesRemoveOnlyAtOne() =
        runRobolectricComposeUiTest {
            var places by mutableStateOf(RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn))
            var placeTabCount by mutableStateOf(AppShellPhoneDefaultPlaceTabs)
            val state = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = places,
                        artifactsEnabled = false,
                        isGuest = true,
                        maxPlaceTabs = placeTabCount,
                    )
                val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = true, artifacts = false)
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = false,
                                        isGuest = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = placeTabCount,
                                        initialEditMode = true,
                                        onSaveOrder = { next -> places = next.map(RaftRailPlace::builtIn) },
                                        onSaveTabCount = { nextCount -> placeTabCount = nextCount },
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            // Even with empty More initially, guest can shrink 4 -> 3 -> 2 -> 1.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("search"), useUnmergedTree = true)
                .assertIsEnabled()
                .performClick()
            waitForIdle()
            assertEquals(3, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()

            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("tasks"), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("activity"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, placeTabCount)
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("chat"), useUnmergedTree = true).assertIsNotEnabled()
        }

    @Test
    fun flagOffLeavesLegacyPopoverUnchangedWithSettingsInDestinationsGrid() =
        runRobolectricComposeUiTest {
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val entries = raftServerMenuEntriesFor(model.entries, wide = false, guest = false, artifacts = true)

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig = null,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.SETTINGS_ACTION_ROW, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).fetchSemanticsNodes().size)
            // Legacy Settings destination still renders in the bottom destinations grid.
            onNodeWithContentDescription("Settings").assertIsDisplayed()
            assertEquals(0, onAllNodesWithText("Edit navigation bar", useUnmergedTree = true).fetchSemanticsNodes().size)
        }

    @Test
    fun androidBottomBarLongPressTriggersEditCallbackForPlaceTabsOnly() =
        runRobolectricComposeUiTest {
            val longPressedKeys = mutableListOf<String>()
            val items =
                listOf(
                    RaftBottomTabItemPayload(key = "home", label = "Home", iconName = RaftLucideIconName.House, selected = true),
                    RaftBottomTabItemPayload(key = "activity", label = "Activity", iconName = RaftLucideIconName.Activity),
                    RaftBottomTabItemPayload(key = AppShellServerTabKey, label = "Botiverse", iconName = RaftLucideIconName.Server, opensPanel = true),
                )

            setContent {
                RaftDesignSystemTheme {
                    RaftBottomTabBar(
                        items = items,
                        onSelect = {},
                        onLongPress = { key -> longPressedKeys += key },
                    )
                }
            }

            waitForIdle()
            onNodeWithText("Activity").performTouchInput { longClick() }
            waitForIdle()
            assertEquals(listOf("activity"), longPressedKeys)

            // Server tab must never invoke the place-tab edit long-press handler.
            onNodeWithText("Botiverse").performTouchInput { longClick() }
            waitForIdle()
            assertEquals(listOf("activity"), longPressedKeys)
        }

    @Test
    fun tabBarAppsOffHidesInstalledAppsInPopoverGridAndEditMode() =
        runRobolectricComposeUiTest {
            val stampId = "11111111-1111-4111-8111-111111111111"
            val stampApp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build")
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + RaftRailPlace.app(stampApp)
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = false,
                )
            val entries = appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        appsEnabled = false,
                                        resolveAppIconUrl = { it },
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(0, onAllNodesWithText("Stamp", useUnmergedTree = true).fetchSemanticsNodes().size)

            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(0, onAllNodesWithText("Stamp", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals(
                0,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$stampId"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
        }

    @Test
    fun tabBarAppsOnRendersAppTilesWithoutBadgesSupportsOpenLongPressEditAndAtomicSave() =
        runRobolectricComposeUiTest {
            val stampId = "11111111-1111-4111-8111-111111111111"
            val vaultId = "22222222-2222-4222-8222-222222222222"
            val stampApp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build")
            val vaultApp = RaftRailPlaceApp(vaultId, "Vault", null, "https://vault.example.test")
            val appsByKey = mapOf("app:$stampId" to stampApp, "app:$vaultId" to vaultApp)
            var places by mutableStateOf(
                RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) +
                    listOf(RaftRailPlace.app(stampApp), RaftRailPlace.app(vaultApp)),
            )
            // With artifacts OFF and 5 tabs on the bar, 2 built-ins (computers, apps) overflow,
            // leaving 2 open slots in the single 4-tile row for Stamp and Vault.
            var placeTabCount by mutableStateOf(5)
            val openedApps = mutableListOf<RaftRailPlaceApp>()
            val atomicSaves = mutableListOf<Pair<List<String>, Int>>()
            var enterEditCalls = 0
            val state = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = places,
                        artifactsEnabled = false,
                        isGuest = false,
                        maxPlaceTabs = placeTabCount,
                        appsEnabled = true,
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = emptyList(),
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = false,
                                        isGuest = false,
                                        appsEnabled = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = placeTabCount,
                                        maxTabBarPlaceCount = AppShellPhoneAndroidMaxPlaceTabs,
                                        phoneTabKeys = tabKeys,
                                        onPickAppPlace = { openedApps += it },
                                        onSaveOrder = {},
                                        onSaveEdit = { nextKeys, nextCount ->
                                            atomicSaves += nextKeys to nextCount
                                            placeTabCount = nextCount
                                            places =
                                                nextKeys.map { key ->
                                                    appsByKey[key]?.let(RaftRailPlace::app) ?: RaftRailPlace.builtIn(key)
                                                }
                                        },
                                        onResetToDefault = {
                                            placeTabCount = AppShellPhoneDefaultPlaceTabs
                                            places =
                                                RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) +
                                                    listOf(RaftRailPlace.app(stampApp), RaftRailPlace.app(vaultApp))
                                        },
                                        onEnterEditMode = { enterEditCalls += 1 },
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true).assertIsDisplayed()
            // Installed Apps filling open slots in the 1-row grid render with their names and zero badge/dot.
            onNodeWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile("app:$stampId"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile("app:$vaultId"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithContentDescription("Stamp").assertIsDisplayed()
            onNodeWithContentDescription("Vault").assertIsDisplayed()
            assertEquals(0, onAllNodesWithContentDescription("Stamp, Needs attention").fetchSemanticsNodes().size)

            // Tapping an App tile opens the App and dismisses the popover.
            onNodeWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile("app:$stampId"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(stampApp), openedApps)
            assertFalse(state.open)

            // Re-open and long-press an App tile in the places grid -> enters Edit mode and refreshes store.
            state.show()
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile("app:$vaultId"), useUnmergedTree = true)
                .performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            assertTrue(enterEditCalls >= 1, "Expected entering Edit mode to trigger refresh")
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$stampId"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$vaultId"), useUnmergedTree = true).assertIsDisplayed()

            // Shrink Tab bar 5 -> 4, then tap + on Stamp: grows Tab bar 4 -> 5 and commits BOTH mobilePlaces and mobileBarCount in one callback.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("members"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(4, atomicSaves.last().second)

            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("app:$stampId"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(2, atomicSaves.size)
            assertEquals(5, atomicSaves.last().second)
            assertEquals(listOf("chat", "activity", "tasks", "search", "app:$stampId"), atomicSaves.last().first.take(5))
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("app:$stampId"), useUnmergedTree = true).assertIsDisplayed()

            // Tap − on Stamp: shrinks Tab bar 5 -> 4 and moves Stamp to More[0] in one atomic commit.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("app:$stampId"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, atomicSaves.size)
            assertEquals(4, atomicSaves.last().second)
            assertEquals("app:$stampId", atomicSaves.last().first[4])
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$stampId"), useUnmergedTree = true).assertIsDisplayed()

            // Uninstall Vault on server -> Vault disappears cleanly without leaving gaps.
            places = places.filterNot { it.key == "app:$vaultId" }
            waitForIdle()
            assertEquals(
                0,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$vaultId"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("app:$stampId"), useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun androidBottomBarRendersAppPlaceTabWithoutBadgeAndTriggersSelect() =
        runRobolectricComposeUiTest {
            val stampId = "11111111-1111-4111-8111-111111111111"
            val selectedKeys = mutableListOf<String>()
            val longPressedKeys = mutableListOf<String>()
            val items =
                listOf(
                    RaftBottomTabItemPayload(key = "home", label = "Home", iconName = RaftLucideIconName.House, selected = true),
                    RaftBottomTabItemPayload(
                        key = "app:$stampId",
                        label = "Stamp",
                        iconName = RaftLucideIconName.Blocks,
                        isAppPlace = true,
                        avatarSource = null,
                        avatarFallbackLabel = "Stamp",
                    ),
                    RaftBottomTabItemPayload(key = AppShellServerTabKey, label = "Botiverse", iconName = RaftLucideIconName.Server, opensPanel = true),
                )

            setContent {
                RaftDesignSystemTheme {
                    RaftBottomTabBar(
                        items = items,
                        onSelect = { selectedKeys += it },
                        onLongPress = { longPressedKeys += it },
                    )
                }
            }

            waitForIdle()
            onNodeWithText("Stamp").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(listOf("app:$stampId"), selectedKeys)

            onNodeWithText("Stamp").performTouchInput { longClick() }
            waitForIdle()
            assertEquals(listOf("app:$stampId"), longPressedKeys)
        }

    @Test
    fun prodV1450ServerWithoutMobileBarCountShrinksFourToOneWithoutSnapBack() =
        runRobolectricComposeUiTest {
            fun prodV1450Body(keys: List<String>, version: Int): String {
                val placesJson = keys.joinToString(prefix = "[", postfix = "]") { """{"kind":"built_in","key":"$it"}""" }
                return """{"mobilePlacesVersion":$version,"mobilePlaces":$placesJson}"""
            }

            var prodKeys = RaftMobileBuiltInPlaceIds
            var prodVersion = 0
            val saveGates = ArrayDeque<CompletableDeferred<Unit>>()
            val recordedBarCounts = mutableListOf<MobilePlacesPatchField<Int?>>()
            val dataSource =
                object : MobilePlacesDataSource {
                    override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> =
                        DataResult.Content(parseRaftMobilePlacesBody(prodV1450Body(prodKeys, prodVersion)))

                    override suspend fun saveServerMobilePlaces(
                        serverId: String,
                        mobilePlaces: MobilePlacesPatchField<List<String>?>,
                        mobileBarCount: MobilePlacesPatchField<Int?>,
                        mobilePlacesVersion: Int,
                    ): MobilePlacesSaveWireResult {
                        recordedBarCounts += mobileBarCount
                        saveGates.removeFirst().await()
                        val nextKeys =
                            when (mobilePlaces) {
                                MobilePlacesPatchField.Unchanged -> prodKeys
                                is MobilePlacesPatchField.Set -> mobilePlaces.value ?: RaftMobileBuiltInPlaceIds
                            }
                        prodKeys = nextKeys
                        prodVersion += 1
                        val parsed = assertNotNull(parseRaftMobilePlacesBody(prodV1450Body(prodKeys, prodVersion)))
                        return MobilePlacesSaveWireResult.Saved(parsed)
                    }
                }
            val initialSnapshot = assertNotNull(parseRaftMobilePlacesBody(prodV1450Body(prodKeys, prodVersion)))
            val tabCountStore = MobilePhoneTabCountStore(preferenceStore = InMemoryRaftKeyValueStore(), nowMillis = { 100L })
            val popoverState = RaftMobileNavServerPopoverState().apply { show() }
            var observedSnapshot: RaftMobilePlacesSnapshot? = null

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val scope = rememberCoroutineScope()
                val mobilePlacesStore =
                    remember(scope) {
                        SharedMobileRailPlacesStore(
                            dataSource = dataSource,
                            scope = scope,
                            isServerEnabled = { true },
                        ).apply {
                            setAccount("acc-1")
                            applySidebarOrderSnapshot("s1", initialSnapshot)
                            setActiveServer("s1")
                            setSurfaceActive(true)
                        }
                    }
                val storeState by mobilePlacesStore.state.collectAsState()
                val tabCountMap by tabCountStore.state.collectAsState()
                val activeSnapshot = storeState.activeSnapshot
                observedSnapshot = activeSnapshot
                val localTabCount =
                    remember(tabCountMap) {
                        tabCountStore.tabCount(
                            accountId = "acc-1",
                            serverId = "s1",
                            defaultCount = AppShellPhoneDefaultPlaceTabs,
                            maxCount = AppShellPhoneMaxPlaceTabs,
                        )
                    }
                val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
                val serverSupportsBarCount = supportedSnapshot != null
                val serverBarCount = supportedSnapshot?.mobileBarCount
                val confirmedServerBarCount = supportedSnapshot?.confirmedMobileBarCount
                val snapshotVersion = activeSnapshot?.mobilePlacesVersion
                LaunchedEffect(snapshotVersion, serverSupportsBarCount, confirmedServerBarCount, serverBarCount) {
                    if (activeSnapshot == null) return@LaunchedEffect
                    reconcileLocalMobilePhoneTabCountFromSnapshot(
                        tabCountStore = tabCountStore,
                        accountId = "acc-1",
                        serverId = "s1",
                        snapshot = activeSnapshot,
                    )
                }
                val effectiveTabCount =
                    remember(serverBarCount, localTabCount) {
                        resolveEffectiveMobilePhoneTabCount(
                            serverBarCount = serverBarCount,
                            localTabCount = localTabCount,
                            maxCount = AppShellPhoneMaxPlaceTabs,
                        )
                    }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = activeSnapshot?.mobilePlaces,
                        artifactsEnabled = true,
                        isGuest = false,
                        maxPlaceTabs = effectiveTabCount,
                    )
                val entries =
                    appShellMobileServerMenuEntries(
                        activeSnapshot?.mobilePlaces,
                        tabKeys,
                        wide = false,
                        guest = false,
                        artifacts = true,
                    )

                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = popoverState,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = activeSnapshot?.mobilePlaces,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = effectiveTabCount,
                                        maxTabBarPlaceCount = AppShellPhoneMaxPlaceTabs,
                                        initialEditMode = true,
                                        onSaveOrder = {},
                                        onSaveEdit = { visibleOrder, nextCount ->
                                            commitMobilePlacesEdit(
                                                serverId = "s1",
                                                accountId = "acc-1",
                                                visibleOrder = visibleOrder,
                                                nextDisplayedTabBarCount = nextCount,
                                                maxTabBarCount = AppShellPhoneMaxPlaceTabs,
                                                store = mobilePlacesStore,
                                                tabCountStore = tabCountStore,
                                                scope = scope,
                                            )
                                        },
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // Shrink 4 -> 3 by removing 4th tab ("search"): flat order unchanged; prod v1.45.0 200 OK omits mobileBarCount.
            val gate1 = CompletableDeferred<Unit>().also { saveGates += it }
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("search"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, tabCountStore.tabCount("acc-1", "s1", maxCount = 4))
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()
            gate1.complete(Unit)
            waitForIdle()
            assertEquals(1, observedSnapshot?.mobilePlacesVersion)
            assertFalse(observedSnapshot?.serverSupportsMobileBarCount == true)
            assertEquals(3, tabCountStore.tabCount("acc-1", "s1", maxCount = 4))
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // Shrink 3 -> 2 ("tasks") and confirm no snap-back after prod v1.45.0 200 OK.
            val gate2 = CompletableDeferred<Unit>().also { saveGates += it }
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("tasks"), useUnmergedTree = true).performClick()
            waitForIdle()
            gate2.complete(Unit)
            waitForIdle()
            assertEquals(2, observedSnapshot?.mobilePlacesVersion)
            assertEquals(2, tabCountStore.tabCount("acc-1", "s1", maxCount = 4))
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("tasks"), useUnmergedTree = true).assertIsDisplayed()

            // Shrink 2 -> 1 ("activity") and confirm stays at 1 with − disabled on the final tab.
            val gate3 = CompletableDeferred<Unit>().also { saveGates += it }
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("activity"), useUnmergedTree = true).performClick()
            waitForIdle()
            gate3.complete(Unit)
            waitForIdle()
            assertEquals(3, observedSnapshot?.mobilePlacesVersion)
            assertEquals(1, tabCountStore.tabCount("acc-1", "s1", maxCount = 4))
            assertEquals(
                listOf<MobilePlacesPatchField<Int?>>(
                    MobilePlacesPatchField.Set(3),
                    MobilePlacesPatchField.Set(2),
                    MobilePlacesPatchField.Set(1),
                ),
                recordedBarCounts,
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("activity"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("chat"), useUnmergedTree = true).assertIsNotEnabled()
        }

    @Test
    fun fourCapDeviceWithStoredFiveRendersFourTabsPreservesFiveOnReorderAndAddAtCapAndWritesOnShrink() =
        runRobolectricComposeUiTest {
            fun serverBody(keys: List<String>, version: Int, barCount: Int?): String {
                val placesJson = keys.joinToString(prefix = "[", postfix = "]") { """{"kind":"built_in","key":"$it"}""" }
                val barCountJson = barCount?.toString() ?: "null"
                return """{"mobilePlacesVersion":$version,"mobileBarCount":$barCountJson,"mobilePlaces":$placesJson}"""
            }

            var serverKeys = RaftMobileBuiltInPlaceIds
            var serverVersion = 10
            var serverBarCountState: Int? = 5
            val recordedBarCounts = mutableListOf<MobilePlacesPatchField<Int?>>()
            val dataSource =
                object : MobilePlacesDataSource {
                    override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> =
                        DataResult.Content(parseRaftMobilePlacesBody(serverBody(serverKeys, serverVersion, serverBarCountState)))

                    override suspend fun saveServerMobilePlaces(
                        serverId: String,
                        mobilePlaces: MobilePlacesPatchField<List<String>?>,
                        mobileBarCount: MobilePlacesPatchField<Int?>,
                        mobilePlacesVersion: Int,
                    ): MobilePlacesSaveWireResult {
                        recordedBarCounts += mobileBarCount
                        val nextKeys =
                            when (mobilePlaces) {
                                MobilePlacesPatchField.Unchanged -> serverKeys
                                is MobilePlacesPatchField.Set -> mobilePlaces.value ?: RaftMobileBuiltInPlaceIds
                            }
                        serverKeys = nextKeys
                        when (mobileBarCount) {
                            MobilePlacesPatchField.Unchanged -> Unit
                            is MobilePlacesPatchField.Set -> serverBarCountState = mobileBarCount.value
                        }
                        serverVersion += 1
                        val parsed = assertNotNull(parseRaftMobilePlacesBody(serverBody(serverKeys, serverVersion, serverBarCountState)))
                        return MobilePlacesSaveWireResult.Saved(parsed)
                    }
                }
            val initialSnapshot = assertNotNull(parseRaftMobilePlacesBody(serverBody(serverKeys, serverVersion, serverBarCountState)))
            val tabCountStore = MobilePhoneTabCountStore(preferenceStore = InMemoryRaftKeyValueStore(), nowMillis = { 100L })
            val popoverState = RaftMobileNavServerPopoverState().apply { show() }

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val scope = rememberCoroutineScope()
                val mobilePlacesStore =
                    remember(scope) {
                        SharedMobileRailPlacesStore(
                            dataSource = dataSource,
                            scope = scope,
                            isServerEnabled = { true },
                        ).apply {
                            setAccount("acc-1")
                            applySidebarOrderSnapshot("s1", initialSnapshot)
                            setActiveServer("s1")
                            setSurfaceActive(true)
                        }
                    }
                val storeState by mobilePlacesStore.state.collectAsState()
                val tabCountMap by tabCountStore.state.collectAsState()
                val activeSnapshot = storeState.activeSnapshot
                val localTabCount =
                    remember(tabCountMap) {
                        tabCountStore.tabCount(
                            accountId = "acc-1",
                            serverId = "s1",
                            defaultCount = AppShellPhoneDefaultPlaceTabs,
                            maxCount = 4,
                        )
                    }
                val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
                val serverSupportsBarCount = supportedSnapshot != null
                val serverBarCount = supportedSnapshot?.mobileBarCount
                val confirmedServerBarCount = supportedSnapshot?.confirmedMobileBarCount
                val snapshotVersion = activeSnapshot?.mobilePlacesVersion
                LaunchedEffect(snapshotVersion, serverSupportsBarCount, confirmedServerBarCount, serverBarCount) {
                    if (activeSnapshot == null) return@LaunchedEffect
                    reconcileLocalMobilePhoneTabCountFromSnapshot(
                        tabCountStore = tabCountStore,
                        accountId = "acc-1",
                        serverId = "s1",
                        snapshot = activeSnapshot,
                    )
                }
                val effectiveTabCount =
                    remember(serverBarCount, localTabCount) {
                        resolveEffectiveMobilePhoneTabCount(
                            serverBarCount = serverBarCount,
                            localTabCount = localTabCount,
                            maxCount = 4,
                        )
                    }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = activeSnapshot?.mobilePlaces,
                        artifactsEnabled = true,
                        isGuest = false,
                        maxPlaceTabs = effectiveTabCount,
                    )
                val entries =
                    appShellMobileServerMenuEntries(
                        activeSnapshot?.mobilePlaces,
                        tabKeys,
                        wide = false,
                        guest = false,
                        artifacts = true,
                    )

                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = popoverState,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 844.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = activeSnapshot?.mobilePlaces,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = effectiveTabCount,
                                        maxTabBarPlaceCount = 4,
                                        initialEditMode = true,
                                        onSaveOrder = {},
                                        onSaveEdit = { visibleOrder, nextCount ->
                                            commitMobilePlacesEdit(
                                                serverId = "s1",
                                                accountId = "acc-1",
                                                visibleOrder = visibleOrder,
                                                nextDisplayedTabBarCount = nextCount,
                                                maxTabBarCount = 4,
                                                store = mobilePlacesStore,
                                                tabCountStore = tabCountStore,
                                                scope = scope,
                                            )
                                        },
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Stored mobileBarCount = 5 renders first 4 places in Tab bar and puts 5th ("artifacts") in More, with zero writes.
            assertEquals(0, recordedBarCounts.size)
            assertEquals(5, tabCountStore.storedCount("acc-1", "s1"))
            assertEquals(4, tabCountStore.tabCount("acc-1", "s1", maxCount = 4))
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Tapping + on "computers" at full 4-slot cap displaces "search" to More[0] and sends mobileBarCount = Unchanged (keeps 5!).
            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("computers"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf<MobilePlacesPatchField<Int?>>(MobilePlacesPatchField.Unchanged), recordedBarCounts)
            assertEquals(5, serverBarCountState)
            assertEquals(5, tabCountStore.storedCount("acc-1", "s1"))
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("computers"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("search"), useUnmergedTree = true).assertIsDisplayed()

            // Reordering inside Tab bar (drag "chat" to slot 1) also sends mobileBarCount = Unchanged (keeps 5!).
            val chatBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            val activityBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("activity"), useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true)
                .performTouchInput {
                    down(center)
                    val dx = (activityBounds.left - chatBounds.left).toPx()
                    moveBy(Offset(12.dp.toPx(), 0f))
                    moveBy(Offset(dx - 12.dp.toPx(), 0f))
                    up()
                }
            waitForIdle()
            assertEquals(
                listOf<MobilePlacesPatchField<Int?>>(
                    MobilePlacesPatchField.Unchanged,
                    MobilePlacesPatchField.Unchanged,
                ),
                recordedBarCounts,
            )
            assertEquals(5, serverBarCountState)
            assertEquals(5, tabCountStore.storedCount("acc-1", "s1"))

            // Explicitly tapping − on "computers" (4 -> 3) DOES send mobileBarCount = Set(3).
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("computers"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf<MobilePlacesPatchField<Int?>>(
                    MobilePlacesPatchField.Unchanged,
                    MobilePlacesPatchField.Unchanged,
                    MobilePlacesPatchField.Set(3),
                ),
                recordedBarCounts,
            )
            assertEquals(3, serverBarCountState)
            assertEquals(3, tabCountStore.storedCount("acc-1", "s1"))
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("computers"), useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h760dp-xxhdpi")
    fun androidFivePlaceEditModeGrowsFourToFiveDisplacesAtFiveAndShrinksToOne() =
        runRobolectricComposeUiTest {
            fun serverBody(keys: List<String>, barCount: Int?, version: Int): String {
                val placesJson = keys.joinToString(prefix = "[", postfix = "]") { """{"kind":"built_in","key":"$it"}""" }
                val barCountJson = barCount?.toString() ?: "null"
                return """{"mobilePlacesVersion":$version,"mobilePlaces":$placesJson,"mobileBarCount":$barCountJson}"""
            }

            var serverKeys = RaftMobileBuiltInPlaceIds
            var serverBarCountState: Int? = null
            var serverVersion = 0
            val recordedBarCounts = mutableListOf<MobilePlacesPatchField<Int?>>()
            val recordedOrders = mutableListOf<List<String>>()
            val dataSource =
                object : MobilePlacesDataSource {
                    override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> =
                        DataResult.Content(parseRaftMobilePlacesBody(serverBody(serverKeys, serverBarCountState, serverVersion)))

                    override suspend fun saveServerMobilePlaces(
                        serverId: String,
                        mobilePlaces: MobilePlacesPatchField<List<String>?>,
                        mobileBarCount: MobilePlacesPatchField<Int?>,
                        mobilePlacesVersion: Int,
                    ): MobilePlacesSaveWireResult {
                        recordedBarCounts += mobileBarCount
                        if (mobilePlaces is MobilePlacesPatchField.Set) {
                            serverKeys = mobilePlaces.value ?: RaftMobileBuiltInPlaceIds
                            recordedOrders += serverKeys
                        }
                        if (mobileBarCount is MobilePlacesPatchField.Set) {
                            serverBarCountState = mobileBarCount.value
                        }
                        serverVersion += 1
                        val parsed =
                            assertNotNull(parseRaftMobilePlacesBody(serverBody(serverKeys, serverBarCountState, serverVersion)))
                        return MobilePlacesSaveWireResult.Saved(parsed)
                    }
                }
            val initialSnapshot =
                assertNotNull(parseRaftMobilePlacesBody(serverBody(serverKeys, serverBarCountState, serverVersion)))
            val tabCountStore = MobilePhoneTabCountStore(preferenceStore = InMemoryRaftKeyValueStore(), nowMillis = { 100L })
            val popoverState = RaftMobileNavServerPopoverState().apply { show() }
            val maxPlaces = AppShellPhoneAndroidMaxPlaceTabs

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val scope = rememberCoroutineScope()
                val mobilePlacesStore =
                    remember(scope) {
                        SharedMobileRailPlacesStore(
                            dataSource = dataSource,
                            scope = scope,
                            isServerEnabled = { true },
                        ).apply {
                            setAccount("acc-1")
                            applySidebarOrderSnapshot("s1", initialSnapshot)
                            setActiveServer("s1")
                            setSurfaceActive(true)
                        }
                    }
                val storeState by mobilePlacesStore.state.collectAsState()
                val tabCountMap by tabCountStore.state.collectAsState()
                val activeSnapshot = storeState.activeSnapshot
                val localTabCount =
                    remember(tabCountMap) {
                        tabCountStore.tabCount(
                            accountId = "acc-1",
                            serverId = "s1",
                            defaultCount = AppShellPhoneDefaultPlaceTabs,
                            maxCount = maxPlaces,
                        )
                    }
                val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
                val serverSupportsBarCount = supportedSnapshot != null
                val serverBarCount = supportedSnapshot?.mobileBarCount
                val confirmedServerBarCount = supportedSnapshot?.confirmedMobileBarCount
                val snapshotVersion = activeSnapshot?.mobilePlacesVersion
                LaunchedEffect(snapshotVersion, serverSupportsBarCount, confirmedServerBarCount, serverBarCount) {
                    if (activeSnapshot == null) return@LaunchedEffect
                    reconcileLocalMobilePhoneTabCountFromSnapshot(
                        tabCountStore = tabCountStore,
                        accountId = "acc-1",
                        serverId = "s1",
                        snapshot = activeSnapshot,
                    )
                }
                val effectiveTabCount =
                    remember(serverBarCount, localTabCount) {
                        resolveEffectiveMobilePhoneTabCount(
                            serverBarCount = serverBarCount,
                            localTabCount = localTabCount,
                            maxCount = maxPlaces,
                        )
                    }
                val tabKeys =
                    appShellDynamicPhoneTabKeys(
                        enabled = true,
                        mobilePlaces = activeSnapshot?.mobilePlaces,
                        artifactsEnabled = true,
                        isGuest = false,
                        maxPlaceTabs = effectiveTabCount,
                    )
                val entries =
                    appShellMobileServerMenuEntries(
                        activeSnapshot?.mobilePlaces,
                        tabKeys,
                        wide = false,
                        guest = false,
                        artifacts = true,
                    )

                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = model,
                                state = popoverState,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = null,
                                screenHeight = 760.dp,
                                entries = entries,
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = activeSnapshot?.mobilePlaces,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = effectiveTabCount,
                                        maxTabBarPlaceCount = maxPlaces,
                                        initialEditMode = true,
                                        onSaveOrder = {},
                                        onSaveEdit = { visibleOrder, nextCount ->
                                            commitMobilePlacesEdit(
                                                serverId = "s1",
                                                accountId = "acc-1",
                                                visibleOrder = visibleOrder,
                                                nextDisplayedTabBarCount = nextCount,
                                                maxTabBarCount = maxPlaces,
                                                store = mobilePlacesStore,
                                                tabCountStore = tabCountStore,
                                                scope = scope,
                                            )
                                        },
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Default mobileBarCount = null starts with 4 places in Tab bar even when Android 5th slot is enabled.
            assertEquals(5, maxPlaces)
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("chat"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("search"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Tap + on artifacts: grows 4 -> 5 and sends mobileBarCount = Set(5).
            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("artifacts"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf<MobilePlacesPatchField<Int?>>(MobilePlacesPatchField.Set(5)), recordedBarCounts)
            assertEquals(5, serverBarCountState)
            assertEquals(5, tabCountStore.storedCount("acc-1", "s1"))
            val fiveTabIds = listOf("chat", "activity", "tasks", "search", "artifacts")
            val fiveBounds =
                fiveTabIds.map { placeId ->
                    onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile(placeId), useUnmergedTree = true)
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()
                }
            for (i in 0 until fiveBounds.lastIndex) {
                assertTrue(
                    fiveBounds[i].right <= fiveBounds[i + 1].left + 0.5.dp,
                    "5-column Tab bar tiles on 360dp must not overlap: ${fiveTabIds[i]}=${fiveBounds[i]}, ${fiveTabIds[i + 1]}=${fiveBounds[i + 1]}",
                )
            }
            fiveTabIds.forEach { placeId ->
                val tileBounds =
                    onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile(placeId), useUnmergedTree = true)
                        .getUnclippedBoundsInRoot()
                val badgeBounds =
                    onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge(placeId), useUnmergedTree = true)
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()
                assertTrue(
                    badgeBounds.right <= tileBounds.right + 0.5.dp && badgeBounds.left >= tileBounds.left,
                    "Remove badge for $placeId must stay within its 5-column tile bounds: badge=$badgeBounds, tile=$tileBounds",
                )
            }

            // Tap + on computers at full 5-slot cap: displaces 5th place ("artifacts") to More[0] and keeps 5 slots.
            onNodeWithTag(RaftMobilePlacesPopoverTags.addBadge("computers"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf<MobilePlacesPatchField<Int?>>(
                    MobilePlacesPatchField.Set(5),
                    MobilePlacesPatchField.Unchanged,
                ),
                recordedBarCounts,
            )
            assertEquals(5, serverBarCountState)
            assertEquals(
                listOf("chat", "activity", "tasks", "search", "computers", "artifacts", "members", "apps"),
                recordedOrders.last(),
            )
            onNodeWithTag(RaftMobilePlacesPopoverTags.tabTile("computers"), useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(RaftMobilePlacesPopoverTags.moreTile("artifacts"), useUnmergedTree = true).assertIsDisplayed()

            // Tap − sequentially: shrinks 5 -> 4 -> 3 -> 2 -> 1 cleanly.
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("computers"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(4, serverBarCountState)

            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("search"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, serverBarCountState)

            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("tasks"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(2, serverBarCountState)

            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("activity"), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, serverBarCountState)
            onNodeWithTag(RaftMobilePlacesPopoverTags.removeBadge("chat"), useUnmergedTree = true).assertIsNotEnabled()
            assertEquals(
                listOf<MobilePlacesPatchField<Int?>>(
                    MobilePlacesPatchField.Set(5),
                    MobilePlacesPatchField.Unchanged,
                    MobilePlacesPatchField.Set(4),
                    MobilePlacesPatchField.Set(3),
                    MobilePlacesPatchField.Set(2),
                    MobilePlacesPatchField.Set(1),
                ),
                recordedBarCounts,
            )
        }

    private fun sampleInstalledApps(count: Int): List<RaftRailPlaceApp> =
        (1..count).map { index ->
            val suffix = index.toString().padStart(12, '0')
            RaftRailPlaceApp(
                clientId = "00000000-0000-4000-8000-$suffix",
                name = "App $index",
                iconUrl = null,
                homepageUrl = "https://app$index.example.test",
            )
        }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
    fun twoServersWithTwentyAppsOnSmallPhoneShowsTwoFullRowsSingleRowGridAndKeepsAppsInEditMode() =
        runRobolectricComposeUiTest {
            val installedApps = sampleInstalledApps(20)
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + installedApps.map(RaftRailPlace::app)
            val twoServers =
                listOf(
                    RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
                    RaftServerSwitcherItem(id = "s2", name = "Open Agent Runtime", slug = "oar", activityUnreadCount = 3L),
                )
            val twoServerModel =
                RaftServerMenuModel(
                    servers = twoServers,
                    currentServer = twoServers.first(),
                    attentionEntries = emptySet(),
                )
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = true,
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = twoServerModel,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = {},
                                topInset = 24.dp,
                                screenHeight = 640.dp,
                                entries = emptyList(),
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        appsEnabled = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = AppShellPhoneDefaultPlaceTabs,
                                        phoneTabKeys = tabKeys,
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val row1Name = onNodeWithText("Botiverse", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            val row2Name = onNodeWithText("Open Agent Runtime", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            val row2Slug = onNodeWithText("/oar", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(
                serverListBounds.top >= 31.5.dp,
                "Popover top must stop below status bar (24dp + 8dp gap), got $serverListBounds",
            )
            assertTrue(
                row1Name.top >= serverListBounds.top && row2Name.top >= row1Name.bottom && row2Slug.bottom <= serverListBounds.bottom + 0.5.dp,
                "Both server rows must render completely unclipped: row1=$row1Name row2=$row2Name/$row2Slug list=$serverListBounds",
            )
            assertTrue(
                serverListBounds.height in 104.dp..124.dp,
                "Expected exact 2-row natural height (~112dp), got ${serverListBounds.height}",
            )

            // Places grid shows exactly 1 row of 4 built-in places, never tiling the 20 installed Apps.
            val gridTileKeys = listOf("artifacts", "members", "computers", "apps")
            val gridTileBounds =
                gridTileKeys.map { key ->
                    onNodeWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile(key), useUnmergedTree = true)
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()
                }
            val firstTop = gridTileBounds.first().top
            gridTileBounds.forEachIndexed { idx, bounds ->
                assertTrue(
                    abs((bounds.top - firstTop).value) <= 1f,
                    "All 4 places grid tiles must sit on a single row: ${gridTileKeys[idx]}=$bounds firstTop=$firstTop",
                )
            }
            installedApps.forEach { app ->
                assertEquals(
                    0,
                    onAllNodesWithTag(RaftMobilePlacesPopoverTags.gridPlaceTile("app:${app.clientId}"), useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .size,
                    "Installed App ${app.name} must not tile in popover places grid when 4 built-ins occupy the row",
                )
            }

            // Opening Edit navigation bar keeps all 20 installed Apps pickable in EDIT_MORE_GRID.
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(
                1,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.moreTile("app:${installedApps.first().clientId}"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
            assertEquals(
                1,
                onAllNodesWithTag(RaftMobilePlacesPopoverTags.moreTile("app:${installedApps.last().clientId}"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size,
            )
        }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
    fun fiveServersWithTwentyAppsOnSmallPhoneShowsAllFiveRowsUnclipped() =
        runRobolectricComposeUiTest {
            val installedApps = sampleInstalledApps(20)
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + installedApps.map(RaftRailPlace::app)
            val fiveServers =
                (1..5).map { idx ->
                    RaftServerSwitcherItem(id = "s$idx", name = "Server $idx", slug = "server-$idx")
                }
            val fiveModel =
                RaftServerMenuModel(
                    servers = fiveServers,
                    currentServer = fiveServers.first(),
                    attentionEntries = emptySet(),
                )
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = true,
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = fiveModel,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = {},
                                topInset = 24.dp,
                                screenHeight = 640.dp,
                                entries = emptyList(),
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        appsEnabled = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = AppShellPhoneDefaultPlaceTabs,
                                        phoneTabKeys = tabKeys,
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val row5Slug = onNodeWithText("/server-5", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(
                serverListBounds.top >= 31.5.dp,
                "Popover top must stop below status bar, got $serverListBounds",
            )
            assertTrue(
                row5Slug.bottom <= serverListBounds.bottom + 0.5.dp,
                "5-server list must show all 5 rows unclipped without internal scroll: row5Slug=$row5Slug list=$serverListBounds",
            )
            assertTrue(
                serverListBounds.height >= 260.dp,
                "Expected natural 5-row height (~268dp), got ${serverListBounds.height}",
            )
        }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
    fun eightServersWithTwentyAppsOnSmallPhoneShowsFourAndHalfRowsScrollCueBelowStatusBar() =
        runRobolectricComposeUiTest {
            val installedApps = sampleInstalledApps(20)
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + installedApps.map(RaftRailPlace::app)
            val eightServers =
                (1..8).map { idx ->
                    RaftServerSwitcherItem(
                        id = "s$idx",
                        name = "Server $idx",
                        slug = "server-$idx",
                        activityUnreadCount = if (idx == 2) 3L else 0L,
                    )
                }
            val eightModel =
                RaftServerMenuModel(
                    servers = eightServers,
                    currentServer = eightServers.first(),
                    attentionEntries = emptySet(),
                )
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = true,
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = eightModel,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = {},
                                topInset = 24.dp,
                                screenHeight = 640.dp,
                                entries = emptyList(),
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        appsEnabled = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = AppShellPhoneDefaultPlaceTabs,
                                        phoneTabKeys = tabKeys,
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val actionGroupBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.ACTION_GROUP, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val placesGridBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()

            assertTrue(
                serverListBounds.top >= 31.5.dp,
                "Popover top must stop below status bar, got $serverListBounds",
            )
            assertTrue(
                serverListBounds.height in 226.dp..250.dp,
                "Expected 8-server list viewport height ~4.5 rows (~238dp), got ${serverListBounds.height}",
            )
            val row4Slug = onNodeWithText("/server-4", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val row5Name = onNodeWithText("Server 5", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val row5Slug = onNodeWithText("/server-5", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(
                row4Slug.bottom <= serverListBounds.bottom + 0.5.dp,
                "Rows 1..4 must fit fully inside SERVER_LIST: row4Slug=$row4Slug list=$serverListBounds",
            )
            assertTrue(
                row5Name.top < serverListBounds.bottom && row5Slug.bottom > serverListBounds.bottom,
                "Row 5 must be half-visible as scroll cue: row5Name=$row5Name row5Slug=$row5Slug list=$serverListBounds",
            )
            assertTrue(
                serverListBounds.bottom < actionGroupBounds.top && actionGroupBounds.bottom < placesGridBounds.top,
                "Expected server list -> actions -> places grid cleanly stacked",
            )

            // Rows 6..8 are scrollable inside SERVER_LIST.
            onNodeWithText("Server 8", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h460dp-xxhdpi")
    fun shortViewportScrollsWholePanelWithoutCrushingFiveServerRows() =
        runRobolectricComposeUiTest {
            val installedApps = sampleInstalledApps(20)
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + installedApps.map(RaftRailPlace::app)
            val fiveServers =
                (1..5).map { idx ->
                    RaftServerSwitcherItem(id = "s$idx", name = "Server $idx", slug = "server-$idx")
                }
            val fiveModel =
                RaftServerMenuModel(
                    servers = fiveServers,
                    currentServer = fiveServers.first(),
                    attentionEntries = emptySet(),
                )
            val state = RaftMobileNavServerPopoverState().apply { show() }
            val tabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = true,
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftAppServerMenuOverlay(
                                model = fiveModel,
                                state = state,
                                anchor = RaftServerMenuAnchor.BottomBar,
                                onPick = {},
                                prefersChineseCommunity = false,
                                onCreateServerClick = {},
                                onInviteHumanClick = {},
                                topInset = 24.dp,
                                screenHeight = 460.dp,
                                entries = emptyList(),
                                mobilePlacesConfig =
                                    RaftServerMenuMobilePlacesConfig(
                                        mobilePlaces = places,
                                        artifactsEnabled = true,
                                        isGuest = false,
                                        appsEnabled = true,
                                        resolveAppIconUrl = { it },
                                        tabBarPlaceCount = AppShellPhoneDefaultPlaceTabs,
                                        phoneTabKeys = tabKeys,
                                        onSaveOrder = {},
                                        onResetToDefault = {},
                                    ),
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val serverListBounds =
                onNodeWithTag(RaftMobilePlacesPopoverTags.SERVER_LIST, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val row5Slug = onNodeWithText("/server-5", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(
                serverListBounds.top >= 31.5.dp,
                "Short viewport popover must stop below status bar (24dp + 8dp), got $serverListBounds",
            )
            assertTrue(
                serverListBounds.height >= 260.dp && row5Slug.bottom <= serverListBounds.bottom + 0.5.dp,
                "5-server list must never be crushed in a short viewport: list=$serverListBounds row5Slug=$row5Slug",
            )
            // Whole panel scrolls as one piece so the places grid at the bottom stays reachable.
            onNodeWithTag(RaftMobilePlacesPopoverTags.PLACES_GRID, useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
        }
}
