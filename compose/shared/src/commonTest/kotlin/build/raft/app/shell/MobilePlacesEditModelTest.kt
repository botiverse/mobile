package build.raft.app.shell

import androidx.compose.ui.geometry.Offset
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobilePlacesEditModelTest {
    private val stampId = "11111111-1111-4111-8111-111111111111"
    private val defaultVisibleAll = RaftMobileBuiltInPlaceIds

    private val standardGeometry =
        MobilePlacesGridGeometry(
            contentLeftPx = 8f,
            contentWidthPx = 344f,
            tileHeightPx = 64f,
            gapPx = 6f,
            tabBarTopPx = 32f,
            tabBarColumns = 4,
            moreTopPx = 136f,
            moreColumns = 4,
        )

    @Test
    fun fromVisibleIdsSplitsFirstFourIntoTabBarAndRestIntoMore() {
        val state = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)
        assertEquals(listOf("chat", "activity", "tasks", "search"), state.tabBarIds)
        assertEquals(listOf("artifacts", "members", "computers", "apps"), state.moreIds)
        assertEquals(defaultVisibleAll, state.orderedVisibleIds)
        assertTrue(state.canRemoveFromTabBar)
    }

    @Test
    fun removeFromTabBarMovesPlaceToFrontOfMoreAndShrinksDownToOneWithoutBackfill() {
        val initial = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)

        // Removing slot 0 ("chat"): shrinks TabBar 4 -> 3, prepends "chat" to front of More (no backfill!).
        val afterThree = initial.removeFromTabBar("chat")
        assertEquals(listOf("activity", "tasks", "search"), afterThree.tabBarIds)
        assertEquals(listOf("chat", "artifacts", "members", "computers", "apps"), afterThree.moreIds)
        assertTrue(afterThree.canRemoveFromTabBar)
        assertEquals(
            afterThree,
            MobilePlacesEditState.fromVisibleIds(afterThree.orderedVisibleIds, tabBarCount = 3),
        )

        // Removing again: 3 -> 2.
        val afterTwo = afterThree.removeFromTabBar("search")
        assertEquals(listOf("activity", "tasks"), afterTwo.tabBarIds)
        assertEquals(listOf("search", "chat", "artifacts", "members", "computers", "apps"), afterTwo.moreIds)
        assertTrue(afterTwo.canRemoveFromTabBar)
        assertEquals(
            afterTwo,
            MobilePlacesEditState.fromVisibleIds(afterTwo.orderedVisibleIds, tabBarCount = 2),
        )

        // Removing again: 2 -> 1.
        val afterOne = afterTwo.removeFromTabBar("activity")
        assertEquals(listOf("tasks"), afterOne.tabBarIds)
        assertEquals(listOf("activity", "search", "chat", "artifacts", "members", "computers", "apps"), afterOne.moreIds)
        assertFalse(afterOne.canRemoveFromTabBar)
        assertEquals(
            afterOne,
            MobilePlacesEditState.fromVisibleIds(afterOne.orderedVisibleIds, tabBarCount = 1),
        )

        // Removing the sole remaining tab is refused (min-1 tab bar rule).
        assertEquals(afterOne, afterOne.removeFromTabBar("tasks"))

        // Unknown / More place is a no-op.
        assertEquals(initial, initial.removeFromTabBar("apps"))
        assertEquals(initial, initial.removeFromTabBar("unknown"))
    }

    @Test
    fun addToTabBarAppendsWhenUnderMaxAndBumpsLastSlotToFrontOfMoreWhenFull() {
        // Under 4 tabs: grows TabBar 1 -> 2 -> 3 -> 4 without bumping.
        val oneTab = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("activity", "tasks", "search"))
        val twoTabs = oneTab.addToTabBar("search")
        assertEquals(listOf("chat", "search"), twoTabs.tabBarIds)
        assertEquals(listOf("activity", "tasks"), twoTabs.moreIds)

        val threeTabs = twoTabs.addToTabBar("tasks")
        assertEquals(listOf("chat", "search", "tasks"), threeTabs.tabBarIds)
        assertEquals(listOf("activity"), threeTabs.moreIds)

        val fourTabs = threeTabs.addToTabBar("activity")
        assertEquals(listOf("chat", "search", "tasks", "activity"), fourTabs.tabBarIds)
        assertEquals(emptyList(), fourTabs.moreIds)

        // Full 4 tabs: puts added place at slot 4 and bumps old slot 4 ("search") to More[0].
        val full = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)
        val afterBump = full.addToTabBar("computers")
        assertEquals(listOf("chat", "activity", "tasks", "computers"), afterBump.tabBarIds)
        assertEquals(listOf("search", "artifacts", "members", "apps"), afterBump.moreIds)
        assertEquals(afterBump, MobilePlacesEditState.fromVisibleIds(afterBump.orderedVisibleIds))

        // Already on tab bar is a no-op.
        assertEquals(full, full.addToTabBar("chat"))
    }

    @Test
    fun removeIsAllowedForGuestWithEmptyMoreAndDisabledOnlyAtOneTab() {
        val singleTab = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("tasks"))
        assertFalse(singleTab.canRemoveFromTabBar)
        assertEquals(singleTab, singleTab.removeFromTabBar("chat"))

        // Guest with Artifacts OFF sees 4 built-ins with More initially empty -> can still shrink 4 -> 3 -> 2 -> 1!
        val guestNoArtifacts =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = defaultVisibleAll.map(RaftRailPlace::builtIn),
                artifactsEnabled = false,
                isGuest = true,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), guestNoArtifacts.tabBarIds)
        assertEquals(emptyList(), guestNoArtifacts.moreIds)
        assertTrue(guestNoArtifacts.canRemoveFromTabBar)

        val guestThree = guestNoArtifacts.removeFromTabBar("search")
        assertEquals(listOf("chat", "activity", "tasks"), guestThree.tabBarIds)
        assertEquals(listOf("search"), guestThree.moreIds)
        val guestOne = guestThree.removeFromTabBar("tasks").removeFromTabBar("activity")
        assertEquals(listOf("chat"), guestOne.tabBarIds)
        assertEquals(listOf("activity", "tasks", "search"), guestOne.moreIds)
        assertFalse(guestOne.canRemoveFromTabBar)
        assertEquals(guestOne, guestOne.removeFromTabBar("chat"))
    }

    @Test
    fun reorderWithinTabBarAndWithinMoreStayIsolated() {
        val initial = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)

        val reorderedTabs = initial.reorderWithinTabBar(0, 3)
        assertEquals(listOf("activity", "tasks", "search", "chat"), reorderedTabs.tabBarIds)
        assertEquals(initial.moreIds, reorderedTabs.moreIds)

        val reorderedMore = reorderedTabs.reorderWithinMore(3, 1)
        assertEquals(reorderedTabs.tabBarIds, reorderedMore.tabBarIds)
        assertEquals(listOf("artifacts", "apps", "members", "computers"), reorderedMore.moreIds)

        // Out-of-bounds or same-index moves are no-ops.
        assertEquals(initial, initial.reorderWithinTabBar(-1, 2))
        assertEquals(initial, initial.reorderWithinTabBar(1, 1))
        assertEquals(initial, initial.reorderWithinMore(0, 10))
    }

    @Test
    fun moveAcrossSectionsHandlesAllFourDirectionsMinOneAndMaxDisplacement() {
        val initial = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)

        // More -> TabBar when full (== 4): inserts at index 1, displaces last tab ("search") to More[0].
        val moreToFullTab = initial.moveAcrossSections("members", MobilePlacesEditSection.TabBar, 1)
        assertEquals(listOf("chat", "members", "activity", "tasks"), moreToFullTab.tabBarIds)
        assertEquals(listOf("search", "artifacts", "computers", "apps"), moreToFullTab.moreIds)

        // TabBar -> More (> 1 tabs): shrinks TabBar 4 -> 3 (no auto-backfill!) and inserts "chat" at More[2].
        val tabToMore = moreToFullTab.moveAcrossSections("chat", MobilePlacesEditSection.More, 2)
        assertEquals(listOf("members", "activity", "tasks"), tabToMore.tabBarIds)
        assertEquals(listOf("search", "artifacts", "chat", "computers", "apps"), tabToMore.moreIds)

        // Same-section drag via moveAcrossSections.
        val withinTab = tabToMore.moveAcrossSections("tasks", MobilePlacesEditSection.TabBar, 0)
        assertEquals(listOf("tasks", "members", "activity"), withinTab.tabBarIds)
        assertEquals(tabToMore.moreIds, withinTab.moreIds)

        val withinMore = withinTab.moveAcrossSections("apps", MobilePlacesEditSection.More, 0)
        assertEquals(withinTab.tabBarIds, withinMore.tabBarIds)
        assertEquals(listOf("apps", "search", "artifacts", "chat", "computers"), withinMore.moreIds)

        // More -> TabBar when under max (< 4): grows TabBar 3 -> 4 without bumping.
        val grewTab = withinMore.moveAcrossSections("chat", MobilePlacesEditSection.TabBar, 1)
        assertEquals(listOf("tasks", "chat", "members", "activity"), grewTab.tabBarIds)
        assertEquals(listOf("apps", "search", "artifacts", "computers"), grewTab.moreIds)

        // TabBar -> More when only 1 tab remains: refused (min-1 tab rule).
        val singleTab = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("activity", "tasks"))
        assertEquals(singleTab, singleTab.moveAcrossSections("chat", MobilePlacesEditSection.More, 0))
    }

    @Test
    fun accessibleMoveLeftAndMoveRightTraverseAcrossTabBarAndMoreBoundary() {
        val initial = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)
        assertFalse(initial.canMoveLeft("chat"))
        assertTrue(initial.canMoveRight("chat"))
        assertTrue(initial.canMoveLeft("apps"))
        assertFalse(initial.canMoveRight("apps"))

        // Moving More[0] ("artifacts") left crosses into Tab bar slot 4, bumping "search" to More[0].
        val crossedLeft = initial.moveLeft("artifacts")
        assertEquals(listOf("chat", "activity", "tasks", "artifacts"), crossedLeft.tabBarIds)
        assertEquals(listOf("search", "members", "computers", "apps"), crossedLeft.moreIds)

        // Moving Tab bar slot 4 ("artifacts") right crosses back into More[0].
        assertEquals(initial, crossedLeft.moveRight("artifacts"))

        // Works cleanly when TabBar has only 1 item (preserves tab count = 1 while swapping place).
        val singleTab = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("activity", "tasks"))
        val swappedSingle = singleTab.moveLeft("activity")
        assertEquals(listOf("activity"), swappedSingle.tabBarIds)
        assertEquals(listOf("chat", "tasks"), swappedSingle.moreIds)
    }

    @Test
    fun mergedWithStoredKeysPreservesHiddenBuiltInsAndApps() {
        val stampApp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build")
        val storedPlaces =
            listOf(
                RaftRailPlace.builtIn("chat"),
                RaftRailPlace.builtIn("activity"),
                RaftRailPlace.builtIn("tasks"),
                RaftRailPlace.builtIn("search"),
                RaftRailPlace.builtIn("artifacts"),
                RaftRailPlace.app(stampApp),
                RaftRailPlace.builtIn("members"),
                RaftRailPlace.builtIn("computers"),
                RaftRailPlace.builtIn("apps"),
            )
        val storedKeys = storedPlaces.map { it.key }

        // Member with Artifacts OFF edits computers onto the tab bar; hidden `artifacts` & `app:$stampId` stay preserved.
        val editNoArtifacts =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = storedPlaces,
                artifactsEnabled = false,
                isGuest = false,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), editNoArtifacts.tabBarIds)
        assertEquals(listOf("members", "computers", "apps"), editNoArtifacts.moreIds)

        val updated = editNoArtifacts.addToTabBar("computers")
        val merged = updated.mergedWithStoredKeys(storedKeys)
        assertEquals(
            listOf("chat", "activity", "tasks", "computers", "artifacts", "app:$stampId", "search", "members", "apps"),
            merged,
        )

        // Guest with Artifacts OFF shrinks & reorders visible places; hidden built-ins & apps stay intact.
        val guestEdit =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = storedPlaces,
                artifactsEnabled = false,
                isGuest = true,
            )
        val guestReordered = guestEdit.removeFromTabBar("chat").reorderWithinTabBar(2, 0)
        val guestMerged = guestReordered.mergedWithStoredKeys(storedKeys)
        assertEquals(
            listOf("search", "activity", "tasks", "chat", "artifacts", "app:$stampId", "members", "computers", "apps"),
            guestMerged,
        )
    }

    @Test
    fun liveDragPreviewHandlesWithinSectionCrossSectionRefusalAndCancel() {
        val full = MobilePlacesEditState.fromVisibleIds(defaultVisibleAll)

        // Within TabBar: dragging "chat" (index 0) to index 2 closes origin, shifts activity & tasks left, places placeholder at 2.
        val withinTab = assertNotNull(full.liveDragPreview("chat", MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2)))
        assertFalse(withinTab.refused)
        assertEquals(listOf("activity", "tasks", "chat", "search"), withinTab.state.tabBarIds)
        assertEquals(full.moreIds, withinTab.state.moreIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2), withinTab.placeholder)

        // Within More: dragging "artifacts" (0) to index 3 closes origin and opens placeholder at More[3].
        val withinMore = assertNotNull(full.liveDragPreview("artifacts", MobilePlacesDropTarget(MobilePlacesEditSection.More, 3)))
        assertFalse(withinMore.refused)
        assertEquals(listOf("members", "computers", "apps", "artifacts"), withinMore.state.moreIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.More, 3), withinMore.placeholder)

        // TabBar -> More (> 1 tabs): TabBar shrinks 4 -> 3, More grows 4 -> 5 with placeholder at More[1].
        val tabToMore = assertNotNull(full.liveDragPreview("activity", MobilePlacesDropTarget(MobilePlacesEditSection.More, 1)))
        assertFalse(tabToMore.refused)
        assertEquals(listOf("chat", "tasks", "search"), tabToMore.state.tabBarIds)
        assertEquals(listOf("artifacts", "activity", "members", "computers", "apps"), tabToMore.state.moreIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.More, 1), tabToMore.placeholder)

        // More -> TabBar (== 4): origin closes in More, placeholder opens at TabBar[1], last tab ("search") slides to More[0].
        val moreToFullTab = assertNotNull(full.liveDragPreview("computers", MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 1)))
        assertFalse(moreToFullTab.refused)
        assertEquals(listOf("chat", "computers", "activity", "tasks"), moreToFullTab.state.tabBarIds)
        assertEquals(listOf("search", "artifacts", "members", "apps"), moreToFullTab.state.moreIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 1), moreToFullTab.placeholder)

        // More -> TabBar (< 4): origin closes in More, TabBar grows 2 -> 3 with placeholder at trailing index 2.
        val twoTab = MobilePlacesEditState(tabBarIds = listOf("chat", "activity"), moreIds = listOf("tasks", "search", "artifacts"))
        val moreToPartialTab = assertNotNull(twoTab.liveDragPreview("artifacts", MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2)))
        assertFalse(moreToPartialTab.refused)
        assertEquals(listOf("chat", "activity", "artifacts"), moreToPartialTab.state.tabBarIds)
        assertEquals(listOf("tasks", "search"), moreToPartialTab.state.moreIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2), moreToPartialTab.placeholder)

        // TabBar -> More (== 1 tab): refused, keeps sole tab anchored at TabBar[0].
        val oneTab = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("activity", "tasks"))
        val refused = assertNotNull(oneTab.liveDragPreview("chat", MobilePlacesDropTarget(MobilePlacesEditSection.More, 0)))
        assertTrue(refused.refused)
        assertEquals(oneTab, refused.state)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 0), refused.placeholder)

        // Hovering outside (null target) restores original state and origin placeholder (cancel preview).
        val canceled = assertNotNull(full.liveDragPreview("chat", null))
        assertFalse(canceled.refused)
        assertEquals(full, canceled.state)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 0), canceled.placeholder)
    }

    @Test
    fun resolveInsertionTargetUsesDeterministicGeometryWithoutOscillationAcrossMultiRowAndCrossSection() {
        val twoTabState =
            MobilePlacesEditState(
                tabBarIds = listOf("chat", "activity"),
                moreIds = listOf("tasks", "search", "artifacts", "members", "computers", "apps"),
            )

        // Within multi-row 4-column More grid: dragging "tasks" (row 0 col 0) over row 1 col 1 -> More[5].
        val row1Col1Center = standardGeometry.slotRect(MobilePlacesEditSection.More, 5).center
        val hitRow1 =
            resolveMobilePlacesInsertionTarget(
                pointerLocal = row1Col1Center,
                baseState = twoTabState,
                draggedPlaceId = "tasks",
                geometry = standardGeometry,
            )
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.More, 5), hitRow1)

        // Trailing empty space at row 1 col 3 clamps to final valid slot More[5], never jumping back up to row 0 col 3.
        val row1Col3Center = standardGeometry.slotRect(MobilePlacesEditSection.More, 7).center
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.More, 5),
            resolveMobilePlacesInsertionTarget(row1Col3Center, twoTabState, "tasks", standardGeometry),
        )

        // More -> TabBar when TabBar has 2 items (< 4): hovering slot 2 or slot 3 appends at trailing slot TabBar[2].
        val tabSlot2Center = standardGeometry.slotRect(MobilePlacesEditSection.TabBar, 2).center
        val tabSlot3Center = standardGeometry.slotRect(MobilePlacesEditSection.TabBar, 3).center
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2),
            resolveMobilePlacesInsertionTarget(tabSlot2Center, twoTabState, "tasks", standardGeometry),
        )
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 2),
            resolveMobilePlacesInsertionTarget(tabSlot3Center, twoTabState, "tasks", standardGeometry),
        )

        // Stationary pointer across repeated ticks produces identical target (deterministic, zero oscillation).
        val repeated =
            List(10) {
                resolveMobilePlacesInsertionTarget(row1Col1Center, twoTabState, "tasks", standardGeometry)
            }
        assertTrue(repeated.all { it == hitRow1 })

        // TabBar -> empty More grid still resolves More[0] cleanly.
        val emptyMoreState = MobilePlacesEditState(tabBarIds = listOf("chat", "activity", "tasks", "search"), moreIds = emptyList())
        val moreSlot0Center = standardGeometry.slotRect(MobilePlacesEditSection.More, 0).center
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.More, 0),
            resolveMobilePlacesInsertionTarget(moreSlot0Center, emptyMoreState, "search", standardGeometry),
        )

        // TabBar -> More when only 1 tab remains clamps back to TabBar[0] (min-1 refusal).
        val oneTabState = MobilePlacesEditState(tabBarIds = listOf("chat"), moreIds = listOf("activity", "tasks"))
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 0),
            resolveMobilePlacesInsertionTarget(moreSlot0Center, oneTabState, "chat", standardGeometry),
        )

        // Pointer dragged outside cancel margin returns null (cancel).
        assertNull(
            resolveMobilePlacesInsertionTarget(
                pointerLocal = Offset(500f, 500f),
                baseState = twoTabState,
                draggedPlaceId = "tasks",
                geometry = standardGeometry,
                outsideCancelMarginPx = 40f,
            ),
        )
    }

    @Test
    fun bothAndroidAndIosCapAtFourPlaceTabsClampLegacyFiveAndDisplaceOldFourthToMoreFront() {
        val androidMax = appShellPhoneMaxPlaceTabs(isAndroid = true)
        val iosMax = appShellPhoneMaxPlaceTabs(isAndroid = false)
        assertEquals(4, androidMax)
        assertEquals(4, iosMax)

        // Legacy tabBarCount = 5 from an older Android build clamps safely to 4 place tabs (+ Server = 5 total).
        val initial =
            MobilePlacesEditState.fromVisibleIds(
                visibleIds = defaultVisibleAll,
                maxTabBarCount = androidMax,
                tabBarCount = 5,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), initial.tabBarIds)
        assertEquals(listOf("artifacts", "members", "computers", "apps"), initial.moreIds)
        assertEquals(4, initial.defaultTabBarCount)
        assertEquals(4, initial.maxTabBarCount)

        // Full 4-tab More -> TabBar insertion target resolution stays within 0..3 and never opens a 5th slot.
        for (slot in 0..3) {
            val center = standardGeometry.slotRect(MobilePlacesEditSection.TabBar, slot).center
            assertEquals(
                MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, slot),
                resolveMobilePlacesInsertionTarget(center, initial, "computers", standardGeometry),
            )
        }
        val pastRightEdge =
            Offset(
                x = standardGeometry.slotRect(MobilePlacesEditSection.TabBar, 3).right + 10f,
                y = standardGeometry.slotRect(MobilePlacesEditSection.TabBar, 3).center.y,
            )
        assertEquals(
            MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 3),
            resolveMobilePlacesInsertionTarget(pastRightEdge, initial, "computers", standardGeometry),
        )

        // Full 4-tab More -> TabBar liveDragPreview & commit for every target index 0..3 (and clamped 4)
        // keeps tabBarIds.size == 4 and shifts old 4th tab ("search") to More[0] without dropping anything.
        for (targetIndex in 0..4) {
            val expectedSlot = targetIndex.coerceIn(0, 3)
            val preview =
                assertNotNull(
                    initial.liveDragPreview("computers", MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, targetIndex)),
                )
            assertFalse(preview.refused)
            assertEquals(4, preview.state.tabBarIds.size)
            assertEquals(4, preview.state.moreIds.size)
            assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, expectedSlot), preview.placeholder)
            assertEquals("computers", preview.state.tabBarIds[expectedSlot])
            assertEquals(listOf("search", "artifacts", "members", "apps"), preview.state.moreIds)
            assertEquals(defaultVisibleAll.toSet(), preview.state.orderedVisibleIds.toSet())
            assertEquals(preview.state, initial.moveAcrossSections("computers", MobilePlacesEditSection.TabBar, targetIndex))
        }

        // Full 4-tab + tap puts added item at slot 3 and shifts old 4th tab ("search") to More[0] without dropping anything.
        val addedAtFull = initial.addToTabBar("artifacts")
        assertEquals(listOf("chat", "activity", "tasks", "artifacts"), addedAtFull.tabBarIds)
        assertEquals(listOf("search", "members", "computers", "apps"), addedAtFull.moreIds)

        // Tapping − shrinks 4 -> 3 -> 2 -> 1 without ever auto-backfilling from More.
        val three = addedAtFull.removeFromTabBar("artifacts")
        assertEquals(listOf("chat", "activity", "tasks"), three.tabBarIds)
        assertEquals(listOf("artifacts", "search", "members", "computers", "apps"), three.moreIds)

        // Dragging TabBar -> More shrinks Tab bar directly without auto-backfill.
        val draggedBack = addedAtFull.moveAcrossSections("artifacts", MobilePlacesEditSection.More, 1)
        assertEquals(listOf("chat", "activity", "tasks"), draggedBack.tabBarIds)
        assertEquals(listOf("search", "artifacts", "members", "computers", "apps"), draggedBack.moreIds)
    }

    @Test
    fun appsEnabledAllowsPromotingDraggingReorderingAndRemovingInstalledApps() {
        val vaultId = "22222222-2222-4222-8222-222222222222"
        val stampApp = RaftRailPlaceApp(stampId, "Stamp", "/stamp.png", "https://stamp.build")
        val vaultApp = RaftRailPlaceApp(vaultId, "Vault", null, "https://vault.example.test")
        val withApps =
            defaultVisibleAll.map(RaftRailPlace::builtIn) +
                listOf(RaftRailPlace.app(stampApp), RaftRailPlace.app(vaultApp))

        // appsEnabled = false (Step 1 parity): Apps hidden from both Tab bar and More.
        val appsOff =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = withApps,
                artifactsEnabled = true,
                isGuest = false,
                appsEnabled = false,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), appsOff.tabBarIds)
        assertEquals(listOf("artifacts", "members", "computers", "apps"), appsOff.moreIds)

        // appsEnabled = true: installed Apps appear at the end of More in server order.
        val appsOn =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = withApps,
                artifactsEnabled = true,
                isGuest = false,
                appsEnabled = true,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), appsOn.tabBarIds)
        assertEquals(
            listOf("artifacts", "members", "computers", "apps", "app:$stampId", "app:$vaultId"),
            appsOn.moreIds,
        )

        // Adding Stamp from More onto full 4-slot Tab bar bumps search to More[0] and keeps all places intact.
        val stampOnBar = appsOn.addToTabBar("app:$stampId")
        assertEquals(listOf("chat", "activity", "tasks", "app:$stampId"), stampOnBar.tabBarIds)
        assertEquals(
            listOf("search", "artifacts", "members", "computers", "apps", "app:$vaultId"),
            stampOnBar.moreIds,
        )

        // Dragging Stamp to slot 1 via liveDragPreview opens placeholder at TabBar[1].
        val preview = assertNotNull(stampOnBar.liveDragPreview("app:$stampId", MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 1)))
        assertFalse(preview.refused)
        assertEquals(listOf("chat", "app:$stampId", "activity", "tasks"), preview.state.tabBarIds)
        assertEquals(MobilePlacesDropTarget(MobilePlacesEditSection.TabBar, 1), preview.placeholder)

        // Removing Stamp back to More shrinks TabBar 4 -> 3 and places Stamp at More[0].
        val removedBack = preview.state.removeFromTabBar("app:$stampId")
        assertEquals(listOf("chat", "activity", "tasks"), removedBack.tabBarIds)
        assertEquals("app:$stampId", removedBack.moreIds.first())

        // Dragging Vault from More onto 3-slot Tab bar grows TabBar 3 -> 4 at slot 0.
        val vaultAdded = removedBack.moveAcrossSections("app:$vaultId", MobilePlacesEditSection.TabBar, 0)
        assertEquals(listOf("app:$vaultId", "chat", "activity", "tasks"), vaultAdded.tabBarIds)
        assertFalse("app:$vaultId" in vaultAdded.moreIds)

        // Uninstalled App disappears cleanly on server reload: trailing places shift up without gaps.
        val afterUninstall =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces =
                    listOf(
                        RaftRailPlace.builtIn("chat"),
                        RaftRailPlace.builtIn("activity"),
                        RaftRailPlace.builtIn("tasks"),
                        RaftRailPlace.app(stampApp),
                        RaftRailPlace.builtIn("search"),
                    ),
                artifactsEnabled = true,
                isGuest = false,
                tabBarCount = 4,
                appsEnabled = true,
            )
        assertEquals(listOf("chat", "activity", "tasks", "app:$stampId"), afterUninstall.tabBarIds)
        assertEquals(listOf("search"), afterUninstall.moreIds)

        // Guest with appsEnabled = true still never sees App places.
        val guestWithApps =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = withApps,
                artifactsEnabled = false,
                isGuest = true,
                appsEnabled = true,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), guestWithApps.tabBarIds)
        assertEquals(emptyList(), guestWithApps.moreIds)
    }

    @Test
    fun editModelCleanlySupportsFiveTabCapAndClampsStoredFiveOnFourTabCap() {
        // 5-cap device: default starts at 4, + grows 4 -> 5, next + bumps 5th to More[0], − shrinks 5 -> 4.
        val fiveCapDefault =
            MobilePlacesEditState.fromVisibleIds(
                visibleIds = defaultVisibleAll,
                maxTabBarCount = 5,
                tabBarCount = 4,
            )
        assertEquals(4, fiveCapDefault.tabBarIds.size)
        assertEquals(5, fiveCapDefault.maxTabBarCount)
        assertEquals(4, fiveCapDefault.defaultTabBarCount)

        val grownToFive = fiveCapDefault.addToTabBar("artifacts")
        assertEquals(listOf("chat", "activity", "tasks", "search", "artifacts"), grownToFive.tabBarIds)
        assertEquals(listOf("members", "computers", "apps"), grownToFive.moreIds)

        val bumpedAtFive = grownToFive.addToTabBar("computers")
        assertEquals(listOf("chat", "activity", "tasks", "search", "computers"), bumpedAtFive.tabBarIds)
        assertEquals(listOf("artifacts", "members", "apps"), bumpedAtFive.moreIds)

        val shrunkBackToFour = bumpedAtFive.removeFromTabBar("computers")
        assertEquals(listOf("chat", "activity", "tasks", "search"), shrunkBackToFour.tabBarIds)
        assertEquals(listOf("computers", "artifacts", "members", "apps"), shrunkBackToFour.moreIds)

        // 4-cap device reading stored count = 5 displays first 4 in Tab bar and 5th ("artifacts") first in More.
        val fourCapClamped =
            MobilePlacesEditState.fromVisibleIds(
                visibleIds = defaultVisibleAll,
                maxTabBarCount = 4,
                tabBarCount = 5,
            )
        assertEquals(listOf("chat", "activity", "tasks", "search"), fourCapClamped.tabBarIds)
        assertEquals(listOf("artifacts", "members", "computers", "apps"), fourCapClamped.moreIds)
    }
}
