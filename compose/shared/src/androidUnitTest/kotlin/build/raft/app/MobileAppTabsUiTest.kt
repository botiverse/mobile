package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.shell.AppShellBuiltInContentLayer
import build.raft.app.shell.AppShellMobileAppTabActionMenuOverlay
import build.raft.app.shell.AppShellMobileAppTabController
import build.raft.app.shell.AppShellMobileAppTabHostContent
import build.raft.app.shell.AppShellMobileAppTabWebActions
import build.raft.app.shell.AppShellServerTabKey
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftMobileAppTabTags
import build.raft.app.shell.appShellDynamicPhoneTabKeys
import build.raft.app.shell.buildMobileAppPlacesByKey
import build.raft.app.shell.planRemoveMobileAppFromTabBar
import build.raft.designsystem.text.RaftText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MobileAppTabsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val stampId = "11111111-1111-4111-8111-111111111111"
    private val vaultId = "22222222-2222-4222-8222-222222222222"
    private val linearId = "33333333-3333-4333-8333-333333333333"
    private val figmaId = "44444444-4444-4444-8444-444444444444"

    private val stamp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build/app")
    private val vault = RaftRailPlaceApp(vaultId, "Vault", null, "https://vault.raft.build")
    private val linear = RaftRailPlaceApp(linearId, "Linear", null, "https://linear.app/raft")
    private val figma = RaftRailPlaceApp(figmaId, "Figma", null, "https://figma.com/files")

    @Test
    fun selectingAppTabShowsTopLevelSurfacePreservesThreeLruSlotsAndEvictsFourth() =
        runRobolectricComposeUiTest {
            val controller = AppShellMobileAppTabController(registerEntryToken = { _, _ -> "tok" }, releaseEntryToken = { _, _ -> })
            var selectedTab by mutableStateOf("home")
            val mountsByClientId = linkedMapOf<String, Int>()
            val places =
                listOf(
                    RaftRailPlace.app(stamp),
                    RaftRailPlace.app(vault),
                    RaftRailPlace.app(linear),
                    RaftRailPlace.app(figma),
                ) + RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
            val appMap = buildMobileAppPlacesByKey(places)
            val phoneTabs = listOf("home", "app:$stampId", "app:$vaultId", "app:$linearId", AppShellServerTabKey)

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        val appState = controller.state
                        val tabs =
                            appShellPhoneBottomTabs(
                                selectedTab = selectedTab,
                                homeLabel = "Home",
                                activityLabel = "Activity",
                                searchLabel = "Search",
                                tasksLabel = "Tasks",
                                moreLabel = "More",
                                orderedTabKeys = phoneTabs,
                                appPlacesByKey = appMap,
                                activeAppTabKey = appState.activePlaceKey,
                                clearSelection = appState.unavailableApp != null,
                            )
                        RaftAppShellSurface(
                            shellScope =
                                RaftAppShellScope(
                                    topSafeArea = 24.dp,
                                    bottomSafeArea = 0.dp,
                                    bottomTabBarContentInset = 76.dp,
                                    bottomTabBarOverlaysContent = false,
                                ),
                            bottomTabs = tabs,
                            onBottomTabSelected = { key ->
                                val app = appMap[key]
                                if (app != null) {
                                    if (controller.state.activePlaceKey == key) {
                                        controller.toggleActionMenu(key)
                                    } else {
                                        controller.openOrActivate("srv-1", app)
                                    }
                                } else {
                                    controller.deactivateToBuiltInTab()
                                    selectedTab = key
                                }
                            },
                            showBottomTabs = true,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                AppShellBuiltInContentLayer(visible = !appState.isOverlayVisible) {
                                    Box(Modifier.fillMaxSize().testTag("built_in_home")) {
                                        RaftText("Home feed")
                                    }
                                }
                                AppShellMobileAppTabHostContent(
                                    controller = controller,
                                    onGoToApps = {},
                                ) { slot, _, _, _, _ ->
                                    val mountNumber =
                                        remember(slot.compositionKey) {
                                            val next = (mountsByClientId[slot.clientId] ?: 0) + 1
                                            mountsByClientId[slot.clientId] = next
                                            next
                                        }
                                    Box(Modifier.fillMaxSize().testTag("app_body_${slot.clientId}")) {
                                        RaftText("${slot.app.name} mount #$mountNumber")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithText("Home feed").assertIsDisplayed()

            // Tap Stamp tab on bottom bar -> enters top-level App tab (no Back button, bottom bar visible).
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithText("Stamp mount #1").assertIsDisplayed()
            assertEquals("app:$stampId", controller.state.activePlaceKey)
            onAllNodesWithText("Back").assertCountEquals(0)
            onNodeWithText("Home").assertIsDisplayed()

            // Switch to Home and back to Stamp -> Stamp stays warm without remounting.
            onNodeWithText("Home").performClick()
            waitForIdle()
            onNodeWithText("Home feed").assertIsDisplayed()
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithText("Stamp mount #1").assertIsDisplayed()
            assertEquals(1, mountsByClientId[stampId])

            // Visit Vault and Linear (3 alive total).
            onNodeWithText("Vault").performClick()
            waitForIdle()
            onNodeWithText("Vault mount #1").assertIsDisplayed()
            onNodeWithText("Linear").performClick()
            waitForIdle()
            onNodeWithText("Linear mount #1").assertIsDisplayed()
            assertEquals(3, controller.state.keptTabs.size)

            // Visit 4th App (Figma) -> Stamp (oldest) is evicted; re-opening Stamp mounts #2.
            controller.openOrActivate("srv-1", figma)
            waitForIdle()
            onNodeWithText("Figma mount #1").assertIsDisplayed()
            assertEquals(listOf("app:$vaultId", "app:$linearId", "app:$figmaId"), controller.state.keptTabs.map { it.placeKey })

            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithText("Stamp mount #2").assertIsDisplayed()
            assertEquals(2, mountsByClientId[stampId])
        }

    @Test
    fun retapActionMenuShowsAllActionsConditionalBackToHomeDisabledAtOneTabAndNeverOpenInBrowser() =
        runRobolectricComposeUiTest {
            val controller = AppShellMobileAppTabController(registerEntryToken = { _, _ -> "tok" }, releaseEntryToken = { _, _ -> })
            var mobilePlaces by mutableStateOf(
                listOf(
                    RaftRailPlace.app(stamp),
                    RaftRailPlace.builtIn("chat"),
                    RaftRailPlace.builtIn("activity"),
                    RaftRailPlace.builtIn("tasks"),
                    RaftRailPlace.builtIn("search"),
                ),
            )
            var tabBarCount by mutableIntStateOf(4)
            var reloadedCount = 0
            var homeLoadedCount = 0
            var copiedUrl: String? = null
            var detailsOpened = false
            var editOpened = false
            var lastRemovedToast: String? = null
            var lastUndoAction: (() -> Unit)? = null

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        val appState = controller.state
                        val appMap = buildMobileAppPlacesByKey(mobilePlaces)
                        val tabKeys =
                            appShellDynamicPhoneTabKeys(
                                enabled = true,
                                mobilePlaces = mobilePlaces,
                                artifactsEnabled = true,
                                isGuest = false,
                                maxPlaceTabs = tabBarCount,
                                appsEnabled = true,
                            )
                        val tabs =
                            appShellPhoneBottomTabs(
                                selectedTab = "home",
                                homeLabel = "Home",
                                activityLabel = "Activity",
                                searchLabel = "Search",
                                tasksLabel = "Tasks",
                                moreLabel = "More",
                                orderedTabKeys = tabKeys,
                                appPlacesByKey = appMap,
                                activeAppTabKey = appState.activePlaceKey,
                                clearSelection = appState.unavailableApp != null,
                            )
                        RaftAppShellSurface(
                            shellScope =
                                RaftAppShellScope(
                                    topSafeArea = 24.dp,
                                    bottomSafeArea = 0.dp,
                                    bottomTabBarContentInset = 76.dp,
                                    bottomTabBarOverlaysContent = false,
                                ),
                            bottomTabs = tabs,
                            onBottomTabSelected = { key ->
                                if (key == "app:$stampId") {
                                    if (controller.state.activePlaceKey == key) {
                                        controller.toggleActionMenu(key)
                                    } else {
                                        controller.openOrActivate("srv-1", stamp)
                                    }
                                } else {
                                    controller.deactivateToBuiltInTab()
                                }
                            },
                            showBottomTabs = true,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                AppShellMobileAppTabHostContent(
                                    controller = controller,
                                    onGoToApps = {},
                                ) { slot, _, _, onRegister, onUnregister ->
                                    val actions =
                                        remember(slot.compositionKey) {
                                            AppShellMobileAppTabWebActions(
                                                reload = { reloadedCount += 1 },
                                                loadHomepage = { homeLoadedCount += 1 },
                                                goBack = { false },
                                            )
                                        }
                                    DisposableEffect(slot.placeKey, actions) {
                                        onRegister(actions)
                                        onDispose { onUnregister(actions) }
                                    }
                                    Box(Modifier.fillMaxSize()) {
                                        RaftText("Active ${slot.app.name}")
                                    }
                                }
                                val menuKey = appState.actionMenuPlaceKey
                                val menuApp = menuKey?.let { appMap[it] }
                                val menuSlot = menuKey?.let { appState.slotFor(it) }
                                AppShellMobileAppTabActionMenuOverlay(
                                    app = menuApp,
                                    currentUrl = menuSlot?.currentUrl ?: menuApp?.homepageUrl,
                                    hasLivePage = menuSlot != null,
                                    canRemoveFromNavigationBar = tabBarCount > 1,
                                    showRemoveFromNavigationBar = true,
                                    canEditNavigationBar = true,
                                    navRailActive = false,
                                    phoneTabKeys = tabKeys,
                                    bottomInset = 0.dp,
                                    topInset = 24.dp,
                                    resolveIconUrl = { it },
                                    onDismiss = controller::dismissActionMenu,
                                    onReload = { if (menuKey != null) controller.reload(menuKey) },
                                    onCopyLink = { copiedUrl = menuSlot?.currentUrl ?: menuApp?.homepageUrl },
                                    onBackToAppHome = { if (menuKey != null) controller.loadHomepage(menuKey) },
                                    onAppDetails = { detailsOpened = true },
                                    onRemoveFromNavigationBar = {
                                        val plan =
                                            planRemoveMobileAppFromTabBar(
                                                placeKey = "app:$stampId",
                                                mobilePlaces = mobilePlaces,
                                                artifactsEnabled = true,
                                                isGuest = false,
                                                appsEnabled = true,
                                                currentTabBarCount = tabBarCount,
                                                currentServerBarCount = tabBarCount,
                                            )
                                        if (plan != null) {
                                            val previousPlaces = mobilePlaces
                                            val previousCount = tabBarCount
                                            mobilePlaces = plan.nextOrderedVisibleIds.map { id ->
                                                if (id == "app:$stampId") RaftRailPlace.app(stamp) else RaftRailPlace.builtIn(id)
                                            }
                                            tabBarCount = plan.nextTabBarCount
                                            controller.deactivateToBuiltInTab()
                                            lastRemovedToast = "Removed Stamp from your navigation bar"
                                            lastUndoAction = {
                                                mobilePlaces = previousPlaces
                                                tabBarCount = previousCount
                                                controller.openOrActivate("srv-1", stamp)
                                            }
                                        }
                                    },
                                    onEditNavigationBar = { editOpened = true },
                                )
                            }
                        }
                    }
                }
            }

            waitForIdle()
            // 1st tap selects Stamp; 2nd tap (re-tap) opens action menu.
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithText("Stamp").performClick()
            waitForIdle()

            onNodeWithTag(RaftMobileAppTabTags.ACTION_MENU).assertIsDisplayed()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_RELOAD).assertIsDisplayed().assertIsEnabled()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_COPY_LINK).assertIsDisplayed()
            onAllNodesWithTag(RaftMobileAppTabTags.ACTION_BACK_TO_HOME).assertCountEquals(0)
            onNodeWithTag(RaftMobileAppTabTags.ACTION_APP_DETAILS).assertIsDisplayed()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_REMOVE).assertIsDisplayed().assertIsEnabled()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_EDIT_NAV_BAR).assertIsDisplayed()
            // Strictly NEVER shows "Open in browser".
            onAllNodesWithText("Open in browser", substring = true, ignoreCase = true).assertCountEquals(0)

            // Reload invokes WebView reload action.
            onNodeWithTag(RaftMobileAppTabTags.ACTION_RELOAD).performClick()
            waitForIdle()
            assertEquals(1, reloadedCount)

            // Navigate off-origin -> Back to Stamp home page now appears and copies the current URL.
            controller.updateNavigation("app:$stampId", "https://docs.stamp.build/changelog", canGoBack = true)
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_BACK_TO_HOME).assertIsDisplayed()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_COPY_LINK).performClick()
            waitForIdle()
            assertEquals("https://docs.stamp.build/changelog", copiedUrl)

            // Re-open menu and tap Back to Stamp home page.
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_BACK_TO_HOME).performClick()
            waitForIdle()
            assertEquals(1, homeLoadedCount)

            // Re-open menu and verify App details & Edit navigation bar hooks.
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_APP_DETAILS).performClick()
            waitForIdle()
            assertTrue(detailsOpened)

            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_EDIT_NAV_BAR).performClick()
            waitForIdle()
            assertTrue(editOpened)

            // When only 1 place tab remains on bar, Remove from navigation bar is disabled.
            tabBarCount = 1
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_REMOVE).assertIsNotEnabled()
            controller.dismissActionMenu()
            waitForIdle()

            // Restore 4 tabs, remove Stamp, verify toast + Undo restores exact state.
            tabBarCount = 4
            waitForIdle()
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.ACTION_REMOVE).assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(3, tabBarCount)
            assertNull(controller.state.activePlaceKey)
            assertEquals("Removed Stamp from your navigation bar", lastRemovedToast)
            assertEquals("app:$stampId", mobilePlaces[3].key)

            lastUndoAction?.invoke()
            waitForIdle()
            assertEquals(4, tabBarCount)
            assertEquals("app:$stampId", mobilePlaces.first().key)
            assertEquals("app:$stampId", controller.state.activePlaceKey)
        }

    @Test
    fun uninstallingActiveAppShowsEmptyStateClearsSelectionAndLetsUserLeaveCleanly() =
        runRobolectricComposeUiTest {
            val controller = AppShellMobileAppTabController(registerEntryToken = { _, _ -> "tok" }, releaseEntryToken = { _, _ -> })
            var selectedTab by mutableStateOf("home")
            var places by mutableStateOf(
                listOf(RaftRailPlace.app(stamp)) + RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn),
            )
            var goToAppsCount = 0

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        val appState = controller.state
                        val appMap = buildMobileAppPlacesByKey(places)
                        val tabKeys =
                            appShellDynamicPhoneTabKeys(
                                enabled = true,
                                mobilePlaces = places,
                                artifactsEnabled = true,
                                isGuest = false,
                                maxPlaceTabs = 4,
                                appsEnabled = true,
                            )
                        val tabs =
                            appShellPhoneBottomTabs(
                                selectedTab = selectedTab,
                                homeLabel = "Home",
                                activityLabel = "Activity",
                                searchLabel = "Search",
                                tasksLabel = "Tasks",
                                moreLabel = "More",
                                orderedTabKeys = tabKeys,
                                appPlacesByKey = appMap,
                                activeAppTabKey = appState.activePlaceKey,
                                clearSelection = appState.unavailableApp != null,
                            )
                        RaftAppShellSurface(
                            shellScope =
                                RaftAppShellScope(
                                    topSafeArea = 24.dp,
                                    bottomSafeArea = 0.dp,
                                    bottomTabBarContentInset = 76.dp,
                                    bottomTabBarOverlaysContent = false,
                                ),
                            bottomTabs = tabs,
                            onBottomTabSelected = { key ->
                                val app = appMap[key]
                                if (app != null) {
                                    controller.openOrActivate("srv-1", app)
                                } else {
                                    controller.deactivateToBuiltInTab()
                                    selectedTab = key
                                }
                            },
                            showBottomTabs = true,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                AppShellBuiltInContentLayer(visible = !appState.isOverlayVisible) {
                                    Box(Modifier.fillMaxSize().testTag("built_in_surface")) {
                                        RaftText("Built-in tab: $selectedTab")
                                    }
                                }
                                AppShellMobileAppTabHostContent(
                                    controller = controller,
                                    onGoToApps = {
                                        goToAppsCount += 1
                                        controller.deactivateToBuiltInTab()
                                    },
                                ) { slot, _, _, _, _ ->
                                    Box(Modifier.fillMaxSize()) {
                                        RaftText("Live ${slot.app.name}")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithText("Stamp").performClick()
            waitForIdle()
            onNodeWithText("Live Stamp").assertIsDisplayed()

            // Simulate rail_places:apps_changed removing Stamp.
            places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
            controller.reconcileServerAndAvailability(
                serverId = "srv-1",
                serverName = "Botiverse",
                appsEnabled = true,
                availableAppsByKey = emptyMap(),
                snapshotLoaded = true,
            )
            waitForIdle()

            // App disappeared from bar, WebView disposed, empty state shown without yanking user away.
            onAllNodesWithText("Live Stamp").assertCountEquals(0)
            onNodeWithTag(RaftMobileAppTabTags.UNAVAILABLE_EMPTY_STATE).assertIsDisplayed()
            onNodeWithText("Stamp isn't on Botiverse anymore").assertIsDisplayed()
            onNodeWithTag(RaftMobileAppTabTags.UNAVAILABLE_GO_TO_APPS).assertIsDisplayed()

            // Tapping another tab leaves the empty state cleanly.
            onNodeWithText("Activity").performClick()
            waitForIdle()
            assertFalse(controller.state.isOverlayVisible)
            onAllNodesWithTag(RaftMobileAppTabTags.UNAVAILABLE_EMPTY_STATE).assertCountEquals(0)
            onNodeWithText("Built-in tab: activity").assertIsDisplayed()

            // Re-enter unavailable state and verify "Go to Apps" action fires.
            controller.markUnavailable(serverId = "srv-1", clientId = stampId, appName = "Stamp", serverName = "Botiverse")
            waitForIdle()
            onNodeWithTag(RaftMobileAppTabTags.UNAVAILABLE_GO_TO_APPS).performClick()
            waitForIdle()
            assertEquals(1, goToAppsCount)
            assertFalse(controller.state.isOverlayVisible)
        }
}
