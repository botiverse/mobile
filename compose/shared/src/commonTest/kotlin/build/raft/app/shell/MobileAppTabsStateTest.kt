package build.raft.app.shell

import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftMobilePlacesSnapshot
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobileAppTabsStateTest {
    private val stampId = "11111111-1111-4111-8111-111111111111"
    private val vaultId = "22222222-2222-4222-8222-222222222222"
    private val linearId = "33333333-3333-4333-8333-333333333333"
    private val figmaId = "44444444-4444-4444-8444-444444444444"

    private fun app(
        clientId: String,
        name: String,
        homepageUrl: String,
        iconUrl: String? = "/api/integration-logos/${name.lowercase()}.webp",
    ): RaftRailPlaceApp =
        RaftRailPlaceApp(
            clientId = clientId,
            name = name,
            iconUrl = iconUrl,
            homepageUrl = homepageUrl,
        )

    private val stamp = app(stampId, "Stamp", "https://stamp.build/app")
    private val vault = app(vaultId, "Vault", "https://vault.raft.build")
    private val linear = app(linearId, "Linear", "https://linear.app/raft")
    private val figma = app(figmaId, "Figma", "https://figma.com/files")

    private fun newController(
        releasedTokens: MutableList<Pair<String, String>> = mutableListOf(),
    ): AppShellMobileAppTabController {
        var nextToken = 0
        return AppShellMobileAppTabController(
            keepAliveCap = AppShellMobileAppTabKeepAliveCap,
            registerEntryToken = { _, _ -> "tok-${++nextToken}" },
            releaseEntryToken = { token, owner -> releasedTokens += token to owner },
        )
    }

    @Test
    fun lruKeepAlivePreservesUpToThreeTabsAndEvictsOldestOnFourth() {
        val released = mutableListOf<Pair<String, String>>()
        val controller = newController(released)

        val slot1 = controller.openOrActivate("srv-1", stamp)
        val slot2 = controller.openOrActivate("srv-1", vault)
        val slot3 = controller.openOrActivate("srv-1", linear)

        assertEquals("app:$linearId", controller.state.activePlaceKey)
        assertEquals(listOf("app:$stampId", "app:$vaultId", "app:$linearId"), controller.state.keptTabs.map { it.placeKey })
        assertTrue(released.isEmpty())

        // Re-visiting Stamp reuses its existing slot and bumps its LRU recency so Vault becomes oldest.
        val slot1Again = controller.openOrActivate("srv-1", stamp)
        assertEquals(slot1.compositionKey, slot1Again.compositionKey)
        assertEquals(slot1.entryToken, slot1Again.entryToken)
        assertEquals(3, controller.state.keptTabs.size)

        // Switching to a built-in tab preserves all 3 kept-alive slots.
        controller.deactivateToBuiltInTab()
        assertNull(controller.state.activePlaceKey)
        assertFalse(controller.state.isOverlayVisible)
        assertEquals(3, controller.state.keptTabs.size)
        assertTrue(released.isEmpty())

        // Opening a 4th App (Figma) evicts Vault (oldest visited), releasing only Vault's entry token.
        val slot4 = controller.openOrActivate("srv-1", figma)
        assertEquals("app:$figmaId", controller.state.activePlaceKey)
        assertEquals(listOf("app:$stampId", "app:$linearId", "app:$figmaId"), controller.state.keptTabs.map { it.placeKey })
        assertEquals(listOf(slot2.entryToken to slot2.entryOwnerId), released)
        assertNotEquals(slot3.compositionKey, slot4.compositionKey)
    }

    @Test
    fun serverSwitchLogoutAndFlagOffClearAndDisposeAllSlots() {
        val released = mutableListOf<Pair<String, String>>()
        val controller = newController(released)

        val s1 = controller.openOrActivate("srv-1", stamp)
        val s2 = controller.openOrActivate("srv-1", vault)

        // Switching servers clears and releases every kept-alive slot.
        controller.reconcileServerAndAvailability(
            serverId = "srv-2",
            serverName = "Acme",
            appsEnabled = true,
            availableAppsByKey = emptyMap(),
            snapshotLoaded = true,
        )
        assertEquals(AppShellMobileAppTabsState(), controller.state)
        assertEquals(setOf(s1.entryToken, s2.entryToken), released.map { it.first }.toSet())

        // Turning flag OFF disposes everything too.
        released.clear()
        val s3 = controller.openOrActivate("srv-2", linear)
        controller.reconcileServerAndAvailability(
            serverId = "srv-2",
            serverName = "Acme",
            appsEnabled = false,
            availableAppsByKey = mapOf("app:$linearId" to linear),
            snapshotLoaded = true,
        )
        assertEquals(AppShellMobileAppTabsState(), controller.state)
        assertEquals(listOf(s3.entryToken), released.map { it.first })

        // Logout (serverId == null) disposes everything too.
        released.clear()
        val s4 = controller.openOrActivate("srv-2", figma)
        controller.reconcileServerAndAvailability(
            serverId = null,
            serverName = "",
            appsEnabled = true,
            availableAppsByKey = emptyMap(),
            snapshotLoaded = false,
        )
        assertEquals(AppShellMobileAppTabsState(), controller.state)
        assertEquals(listOf(s4.entryToken), released.map { it.first })
    }

    @Test
    fun uninstallingActiveAppShowsUnavailableEmptyStateWithoutJumpingAway() {
        val released = mutableListOf<Pair<String, String>>()
        val controller = newController(released)

        val stampSlot = controller.openOrActivate("srv-1", stamp)
        controller.openOrActivate("srv-1", vault)
        controller.openOrActivate("srv-1", stamp)
        controller.openActionMenu("app:$stampId")

        // Stamp disappears from placeableApps while Vault remains usable.
        controller.reconcileServerAndAvailability(
            serverId = "srv-1",
            serverName = "Botiverse",
            appsEnabled = true,
            availableAppsByKey = mapOf("app:$vaultId" to vault),
            snapshotLoaded = true,
        )

        assertNull(controller.state.activePlaceKey)
        assertNull(controller.state.actionMenuPlaceKey)
        assertTrue(controller.state.isOverlayVisible)
        assertEquals(listOf("app:$vaultId"), controller.state.keptTabs.map { it.placeKey })
        assertEquals(listOf(stampSlot.entryToken), released.map { it.first })
        val unavailable = assertNotNull(controller.state.unavailableApp)
        assertEquals("srv-1", unavailable.serverId)
        assertEquals(stampId, unavailable.clientId)
        assertEquals("Stamp", unavailable.appName)
        assertEquals("Botiverse", unavailable.serverName)
    }

    @Test
    fun backToAppHomeShownOnlyWhenOffHomepageOrigin() {
        assertFalse(appShellMobileAppTabShowBackToHome("https://stamp.build/app", stamp.homepageUrl))
        assertFalse(appShellMobileAppTabShowBackToHome("https://stamp.build/prs/42", stamp.homepageUrl))
        assertFalse(appShellMobileAppTabShowBackToHome("about:blank", stamp.homepageUrl))
        assertFalse(appShellMobileAppTabShowBackToHome("", stamp.homepageUrl))
        assertTrue(appShellMobileAppTabShowBackToHome("https://docs.stamp.build/guide", stamp.homepageUrl))
        assertTrue(appShellMobileAppTabShowBackToHome("https://github.com/botiverse/mobile", stamp.homepageUrl))
    }

    @Test
    fun actionMenuOrderIncludesConditionalBackToHomeAndNeverOpenInBrowser() {
        val onHome = appShellMobileAppTabMenuActions(showBackToHome = false)
        assertEquals(
            listOf(
                AppShellMobileAppTabMenuAction.Reload,
                AppShellMobileAppTabMenuAction.CopyLink,
                AppShellMobileAppTabMenuAction.AppDetails,
                AppShellMobileAppTabMenuAction.RemoveFromNavigationBar,
                AppShellMobileAppTabMenuAction.EditNavigationBar,
            ),
            onHome,
        )

        val offOrigin = appShellMobileAppTabMenuActions(showBackToHome = true)
        assertEquals(
            listOf(
                AppShellMobileAppTabMenuAction.Reload,
                AppShellMobileAppTabMenuAction.CopyLink,
                AppShellMobileAppTabMenuAction.BackToAppHome,
                AppShellMobileAppTabMenuAction.AppDetails,
                AppShellMobileAppTabMenuAction.RemoveFromNavigationBar,
                AppShellMobileAppTabMenuAction.EditNavigationBar,
            ),
            offOrigin,
        )

        val tabletRail =
            appShellMobileAppTabMenuActions(
                showBackToHome = false,
                showRemoveFromNavigationBar = false,
                canEditNavigationBar = false,
            )
        assertEquals(
            listOf(
                AppShellMobileAppTabMenuAction.Reload,
                AppShellMobileAppTabMenuAction.CopyLink,
                AppShellMobileAppTabMenuAction.AppDetails,
            ),
            tabletRail,
        )
        assertTrue(AppShellMobileAppTabMenuAction.entries.none { it.name.contains("Browser", ignoreCase = true) })
    }

    @Test
    fun planRemoveFromNavigationBarDisabledAtOneTabAndProducesExactUndoPlan() {
        val places =
            listOf(
                RaftRailPlace.app(stamp),
                RaftRailPlace.builtIn("chat"),
                RaftRailPlace.builtIn("activity"),
                RaftRailPlace.builtIn("tasks"),
                RaftRailPlace.builtIn("search"),
                RaftRailPlace.builtIn("artifacts"),
                RaftRailPlace.builtIn("members"),
                RaftRailPlace.builtIn("computers"),
                RaftRailPlace.builtIn("apps"),
            )

        // Last remaining place tab on bar -> cannot remove.
        assertNull(
            planRemoveMobileAppFromTabBar(
                placeKey = "app:$stampId",
                mobilePlaces = places,
                artifactsEnabled = true,
                isGuest = false,
                appsEnabled = true,
                currentTabBarCount = 1,
                currentServerBarCount = 1,
            ),
        )

        // Removing Stamp from a 4-tab bar moves it to More[0] and decrements count to 3.
        val plan =
            assertNotNull(
                planRemoveMobileAppFromTabBar(
                    placeKey = "app:$stampId",
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    appsEnabled = true,
                    currentTabBarCount = 4,
                    currentServerBarCount = 4,
                ),
            )
        assertEquals(3, plan.nextTabBarCount)
        assertEquals("home", plan.nextPrimaryTabKey)
        assertEquals(listOf("chat", "activity", "tasks"), plan.nextOrderedVisibleIds.take(3))
        assertEquals("app:$stampId", plan.nextOrderedVisibleIds[3])
        assertEquals(places.map { it.key }, plan.undoFullKeys)
        assertEquals(4, plan.undoServerBarCount)
        assertEquals(4, plan.undoLocalTabCount)

        // Removing Stamp on a 4-cap device when server holds mobileBarCount = 5 shrinks displayed 4 -> 3
        // while preserving raw undoServerBarCount = 5 so Undo restores the full 5-tab count.
        val planFromFive =
            assertNotNull(
                planRemoveMobileAppFromTabBar(
                    placeKey = "app:$stampId",
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    appsEnabled = true,
                    currentTabBarCount = 4,
                    currentServerBarCount = 5,
                    maxTabBarCount = 4,
                ),
            )
        assertEquals(3, planFromFive.nextTabBarCount)
        assertEquals(5, planFromFive.undoServerBarCount)
        assertEquals(4, planFromFive.undoLocalTabCount)
    }

    @Test
    fun safeAreaPolicyCoversPhoneDockedPhoneFloatingAndWideRail() {
        val canvasArgb = 0xFFFFFFFF.toInt()
        val androidPhone =
            appShellMobileAppTabSafeAreaPolicy(
                topSafeAreaConsumed = false,
                showBottomTabs = true,
                bottomTabBarOverlaysContent = false,
                webViewBottomInset = 56.dp,
                fallbackBackdropArgb = canvasArgb,
            )
        assertTrue(androidPhone.applyTop)
        assertFalse(androidPhone.applyBottom)
        assertTrue(androidPhone.applyIme)
        assertEquals(0f, androidPhone.extraBottomDp)
        assertEquals(WebContainerSafeAreaColorMode.AutoFromPage, androidPhone.colorMode)
        assertEquals(canvasArgb, androidPhone.fallbackBackdropArgb)

        val iosPhone =
            appShellMobileAppTabSafeAreaPolicy(
                topSafeAreaConsumed = false,
                showBottomTabs = true,
                bottomTabBarOverlaysContent = true,
                webViewBottomInset = 64.dp,
                fallbackBackdropArgb = canvasArgb,
            )
        assertTrue(iosPhone.applyTop)
        assertTrue(iosPhone.applyBottom)
        assertEquals(64f, iosPhone.extraBottomDp)

        val wideRailWithTopBar =
            appShellMobileAppTabSafeAreaPolicy(
                topSafeAreaConsumed = true,
                showBottomTabs = false,
                bottomTabBarOverlaysContent = false,
                webViewBottomInset = 0.dp,
                fallbackBackdropArgb = canvasArgb,
            )
        assertFalse(wideRailWithTopBar.applyTop)
        assertTrue(wideRailWithTopBar.applyBottom)
        assertEquals(0f, wideRailWithTopBar.extraBottomDp)
    }

    @Test
    fun bottomBarAndTabletRailSelectionAndClearSelectionFollowActiveAppAndUnavailableState() {
        val orderedWithStamp = listOf(RaftRailPlace.app(stamp)) + RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
        val tabKeys = listOf("app:$stampId", "home", "activity", "tasks", AppShellServerTabKey)
        val appMap = buildMobileAppPlacesByKey(orderedWithStamp)

        assertEquals("app:$stampId", appShellPhonePrimaryTabKey(tabKeys))
        assertEquals("app:$stampId", appShellServerPageOrigin("app:$stampId", null, tabKeys))
        assertTrue("app:$stampId" in appShellTabHistoryRoots(navRailActive = false, phoneTabKeys = tabKeys))

        val activeBar =
            appShellPhoneBottomTabs(
                selectedTab = "home",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
                orderedTabKeys = tabKeys,
                appPlacesByKey = appMap,
                activeAppTabKey = "app:$stampId",
                clearSelection = false,
            )
        assertEquals(listOf("app:$stampId"), activeBar.filter { it.selected }.map { it.key })

        // Uninstalled active App clears all tab highlights.
        val clearedBar =
            appShellPhoneBottomTabs(
                selectedTab = "home",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
                orderedTabKeys = listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey),
                appPlacesByKey = emptyMap(),
                activeAppTabKey = null,
                clearSelection = true,
            )
        assertTrue(clearedBar.none { it.selected })

        // Native tablet rail highlights active App tab and clears all highlights when unavailable.
        val builtInRail =
            listOf(
                RaftBottomTabItemPayload("home", "Chat", RaftLucideIconName.House, selected = true),
                RaftBottomTabItemPayload("activity", "Activity", RaftLucideIconName.Activity, selected = false),
            )
        val snapshot =
            RaftMobilePlacesSnapshot(
                mobilePlaces = orderedWithStamp,
                mobilePlacesVersion = 1,
                placeableApps = listOf(stamp),
            )
        val activeRail =
            appShellResolvedRailItems(
                useNativeMobileRailPlaces = true,
                railWithoutTopBar = false,
                baseRailItems = builtInRail,
                searchLabel = "Search",
                railInlineSecondaryDestination = null,
                mobilePlacesSnapshot = snapshot,
                artifactsEnabled = true,
                isGuest = false,
                desktopRailPlacesSnapshot = null,
                railTabOrder = emptyList(),
                resolveIconUrl = { it },
                appsEnabled = true,
                activeAppTabKey = "app:$stampId",
                clearSelection = false,
            )
        assertEquals(listOf("app:$stampId"), activeRail.filter { it.selected }.map { it.key })

        val clearedRail =
            appShellResolvedRailItems(
                useNativeMobileRailPlaces = true,
                railWithoutTopBar = false,
                baseRailItems = builtInRail,
                searchLabel = "Search",
                railInlineSecondaryDestination = null,
                mobilePlacesSnapshot =
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn),
                        mobilePlacesVersion = 2,
                    ),
                artifactsEnabled = true,
                isGuest = false,
                desktopRailPlacesSnapshot = null,
                railTabOrder = emptyList(),
                resolveIconUrl = { it },
                appsEnabled = true,
                activeAppTabKey = null,
                clearSelection = true,
            )
        assertTrue(clearedRail.none { it.selected })
    }

    @Test
    fun nativeTabBarStatePropagatesIsAppPlaceAvatarAndSuppressesBadges() {
        val appAvatar = RaftNativeTabBarAvatar(width = 2, height = 2, argb = IntArray(4) { 0xFF3366FF.toInt() })
        val items =
            listOf(
                RaftBottomTabItemPayload(
                    key = "app:$stampId",
                    label = "Stamp",
                    iconName = RaftLucideIconName.Blocks,
                    selected = true,
                    badgeCount = 9,
                    attentionDot = true,
                    nativeBadgeCount = 9,
                    isAppPlace = true,
                    avatarSource = "https://api.raft.test/stamp.png",
                    avatarFallbackLabel = "Stamp",
                ),
                RaftBottomTabItemPayload(
                    key = "home",
                    label = "Home",
                    iconName = RaftLucideIconName.House,
                    selected = false,
                ),
            )

        val state = raftNativeTabBarState(items, visible = true, appAvatars = mapOf("app:$stampId" to appAvatar))
        assertEquals("app:$stampId", state.selectedKey)
        val stampItem = state.items.first()
        assertTrue(stampItem.isAppPlace)
        assertEquals(appAvatar, stampItem.avatar)
        assertEquals(0, stampItem.badgeCount)
        assertNull(stampItem.badgeValue)
        assertFalse(stampItem.attentionDot)
        assertEquals("lucide-blocks", stampItem.imageAssetName)
        assertFalse(state.items[1].isAppPlace)
        assertNull(state.items[1].avatar)
    }
}
