package build.raft.app.data

import build.raft.app.shell.APP_SHELL_ANDROID_FIVE_PLACE_TAB_BAR_PROD_ENABLED
import build.raft.app.shell.AppShellPhoneAndroidMaxPlaceTabs
import build.raft.app.shell.AppShellPhoneBottomBarKeys
import build.raft.app.shell.appShellAndroidFivePlaceTabBarEnabled
import build.raft.app.shell.appShellPhoneMaxPlaceTabs
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.shell.AppShellSearchTabKey
import build.raft.app.shell.AppShellServerTabKey
import build.raft.app.shell.AppShellTabHistory
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.RaftLucideIconName
import build.raft.app.shell.RaftMobilePopoverPlaceItem
import build.raft.app.shell.RaftMoreAttention
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.settings.appShellBottomTabsVisible
import build.raft.app.shell.appShellDynamicPhoneTabKeys
import build.raft.app.shell.appShellMobileServerMenuEntries
import build.raft.app.shell.appShellMobileServerPopoverPlaces
import build.raft.app.shell.appShellMoreChildBackTarget
import build.raft.app.shell.appShellPhoneBottomBarSelectedKey
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.shell.appShellPhonePrimaryTabKey
import build.raft.app.shell.appShellPromotedPhoneTabMovesToRailInline
import build.raft.app.shell.appShellResolvedRailItems
import build.raft.app.shell.appShellServerPageOrigin
import build.raft.app.shell.appShellTabBarAppsEnabled
import build.raft.app.shell.appShellTabBarPlacesEnabled
import build.raft.app.shell.appShellTabHistoryRoots
import build.raft.app.shell.MobilePhoneTabCountRecord
import build.raft.app.shell.MobilePhoneTabCountStore
import build.raft.app.shell.MobilePlacesEditState
import build.raft.app.shell.buildMobileAppPlacesByKey
import build.raft.app.shell.commitMobilePlacesEdit
import build.raft.app.shell.decodeMobilePhoneTabCountRecord
import build.raft.app.shell.encodeMobilePhoneTabCountRecord
import build.raft.app.shell.reconcileLocalMobilePhoneTabCountFromSnapshot
import build.raft.app.shell.resolveEffectiveMobilePhoneTabCount
import build.raft.app.shell.resolveMobileBarCountPatchForEdit
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.MobilePlacesUpdated
import build.raft.app.model.RailPlacesAppsChanged
import build.raft.app.model.ServerId
import build.raft.app.shell.projectNativeTabletRailItemsFromMobilePlaces
import build.raft.app.shell.raftMobilePlaceKeyForShellTab
import build.raft.app.shell.raftNativeTabBarState
import build.raft.app.shell.raftShellTabKeyForMobilePlace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Per-server mobile & native tablet/foldable navigation places contract, store, dynamic tab bar,
 * and native tablet rail tests (botiverse/slock #16964, `#proj-mobile:#329`).
 */
class RaftMobileRailPlacesTest {
    private val stampId = "11111111-2222-4333-8444-555555555555"
    private val vaultId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    @Test
    fun canonicalKeyAcceptsEightBuiltInsAndUuidAppsAndRejectsDesktopOnlyKeys() {
        assertEquals(
            listOf("chat", "activity", "tasks", "search", "artifacts", "members", "computers", "apps"),
            RaftMobileBuiltInPlaceIds,
        )
        RaftMobileBuiltInPlaceIds.forEach { id ->
            assertTrue(isRaftMobileBuiltInPlaceId(id), id)
            assertEquals(id, canonicalRaftMobilePlaceKey(id), id)
            assertNotNull(raftShellTabKeyForMobilePlace(id), id)
        }
        assertEquals("app:$stampId", canonicalRaftMobilePlaceKey("app:${stampId.uppercase()}"))
        assertNull(canonicalRaftMobilePlaceKey("assistant"))
        assertNull(canonicalRaftMobilePlaceKey("code"))
        assertNull(canonicalRaftMobilePlaceKey("app:not-a-uuid"))
        assertNull(canonicalRaftMobilePlaceKey("unknown"))

        assertEquals("chat", raftMobilePlaceKeyForShellTab("home"))
        assertEquals("search", raftMobilePlaceKeyForShellTab(AppShellSearchTabKey))
        assertEquals("search", raftMobilePlaceKeyForShellTab(AppShellRailSearchKey))
        assertEquals("artifacts", raftMobilePlaceKeyForShellTab("artifacts"))
        assertEquals("computers", raftMobilePlaceKeyForShellTab("computers"))
        assertEquals("apps", raftMobilePlaceKeyForShellTab("apps"))
    }

    @Test
    fun parseSidebarOrderHydratesMobilePlacesAndFallsBackCleanlyOnLegacyServer() {
        val modernBody =
            """
            {
              "channelOrder": ["ch-1"],
              "placesVersion": 2,
              "places": [
                { "kind": "built_in", "key": "tasks" }
              ],
              "mobilePlacesVersion": 5,
              "mobilePlaces": [
                { "kind": "built_in", "key": "tasks" },
                { "kind": "built_in", "key": "tasks" },
                { "kind": "built_in", "key": "search" },
                { "kind": "built_in", "key": "assistant" },
                { "kind": "built_in", "key": "code" },
                {
                  "kind": "app",
                  "key": "app:${stampId.uppercase()}",
                  "app": {
                    "clientId": "${stampId.uppercase()}",
                    "name": "Stamp",
                    "iconUrl": "/api/integration-logos/stamp.webp",
                    "homepageUrl": "https://stamp.build"
                  }
                },
                {
                  "kind": "app",
                  "key": "app:$vaultId",
                  "app": {
                    "clientId": "$stampId",
                    "name": "Mismatched",
                    "iconUrl": null,
                    "homepageUrl": "https://vault.example.test"
                  }
                },
                { "kind": "built_in", "key": "chat" }
              ],
              "placeableApps": [
                {
                  "clientId": "${stampId.uppercase()}",
                  "name": "Stamp",
                  "iconUrl": "/api/integration-logos/stamp.webp",
                  "homepageUrl": "https://stamp.build"
                }
              ]
            }
            """.trimIndent()
        val parsed = assertNotNull(parseSharedSettingsSidebarOrder(modernBody))
        val mobile = assertNotNull(parsed.mobilePlaces)
        assertEquals(5, mobile.mobilePlacesVersion)
        assertEquals(listOf("tasks", "search", "app:$stampId", "chat"), mobile.mobilePlaces.map { it.key })
        assertEquals("Stamp", mobile.mobilePlaces[2].app?.name)
        assertEquals(stampId, mobile.mobilePlaces[2].app?.clientId)
        assertEquals(listOf(stampId), mobile.placeableApps.map { it.clientId })
        assertEquals(2, parsed.railPlaces?.placesVersion)

        val legacyParsed = assertNotNull(parseSharedSettingsSidebarOrder("""{"channelOrder":["ch-1"],"placesVersion":1,"places":[]}"""))
        assertNull(legacyParsed.mobilePlaces)
        assertNotNull(legacyParsed.railPlaces)
    }

    @Test
    fun buildUpdateBodySupportsNullResetAndMoreThanFiftyKeysWithoutCap() {
        val resetBody = buildRaftMobilePlacesUpdateBody(mobilePlaces = null, mobilePlacesVersion = 4)
        val resetObj = Json.parseToJsonElement(resetBody).jsonObject
        assertEquals(JsonNull, resetObj["mobilePlaces"])
        assertEquals("4", resetObj["mobilePlacesVersion"].toString())

        val extraAppKeys = (1..52).map { index ->
            val hex = index.toString(16).padStart(12, '0')
            "app:11111111-2222-4333-8444-$hex"
        }
        val sixtyKeys = RaftMobileBuiltInPlaceIds + extraAppKeys
        assertEquals(60, sixtyKeys.size)
        val largeBody = buildRaftMobilePlacesUpdateBody(mobilePlaces = sixtyKeys, mobilePlacesVersion = 9)
        val largeObj = Json.parseToJsonElement(largeBody).jsonObject
        assertEquals(60, largeObj["mobilePlaces"]?.jsonArray?.size)
        assertEquals("9", largeObj["mobilePlacesVersion"].toString())
    }

    @Test
    fun parseConflictMatchesMobilePlacesConflictCodeStrictly() {
        val conflictBody =
            """
            {
              "error": "Your mobile places changed on another client",
              "code": "MOBILE_PLACES_VERSION_CONFLICT",
              "mobilePlacesVersion": 8,
              "mobilePlaces": [
                { "kind": "built_in", "key": "artifacts" },
                { "kind": "built_in", "key": "chat" }
              ]
            }
            """.trimIndent()
        val conflict = assertNotNull(parseRaftMobilePlacesConflictBody(conflictBody))
        assertEquals(8, conflict.mobilePlacesVersion)
        assertEquals(listOf("artifacts", "chat"), conflict.mobilePlaces.map { it.key })

        assertNull(
            parseRaftMobilePlacesConflictBody(
                """{"code":"RAIL_PLACES_VERSION_CONFLICT","mobilePlacesVersion":8,"mobilePlaces":[]}""",
            ),
        )
        assertNull(
            parseRaftMobilePlacesConflictBody(
                """{"code":"MOBILE_PLACES_VERSION_CONFLICT","mobilePlacesVersion":-1,"mobilePlaces":[]}""",
            ),
        )
    }

    @Test
    fun visibleReorderAndMergePreserveHiddenBuiltInsAndApps() {
        val full = listOf("chat", "activity", "tasks", "search", "artifacts", "members", "computers", "apps", "app:$stampId")
        val guestReordered = mergeRaftMobilePlacesOrder(full, listOf("tasks", "search", "chat", "activity"))
        assertEquals(
            listOf("tasks", "search", "chat", "activity", "artifacts", "members", "computers", "apps", "app:$stampId"),
            guestReordered,
        )

        val memberNoArtifacts = listOf("computers", "chat", "activity", "tasks", "search", "members", "apps")
        val merged = mergeRaftMobilePlacesOrder(full, memberNoArtifacts)
        assertEquals(
            listOf("computers", "chat", "activity", "tasks", "artifacts", "search", "members", "apps", "app:$stampId"),
            merged,
        )

        val withNewApp = mergeRaftMobilePlacesOrder(full, listOf("app:$vaultId", "chat", "tasks"))
        assertEquals(
            listOf("app:$vaultId", "chat", "tasks", "activity", "search", "artifacts", "members", "computers", "apps", "app:$stampId"),
            withNewApp,
        )
    }

    @Test
    fun realtimeMapperParsesMobilePlacesUpdatedStrictly() {
        val mapper = RealtimeEventMapper()
        assertEquals("mobile_places:updated", RealtimeSocketEvents.MobilePlacesUpdated)
        assertTrue(RealtimeSocketEvents.MobilePlacesUpdated in RealtimeSocketEvents.ServerWireEvents)

        val valid =
            mapper.map(
                RealtimeSocketEvents.MobilePlacesUpdated,
                """
                {
                  "serverId": "srv-1",
                  "mobilePlacesVersion": 6,
                  "mobilePlaces": [
                    { "kind": "built_in", "key": "search" },
                    { "kind": "built_in", "key": "assistant" },
                    {
                      "kind": "app",
                      "key": "app:$stampId",
                      "app": {
                        "clientId": "$stampId",
                        "name": "Stamp",
                        "iconUrl": null,
                        "homepageUrl": "https://stamp.build"
                      }
                    }
                  ]
                }
                """.trimIndent(),
            )
        val event = assertIs<MobilePlacesUpdated>(valid)
        assertEquals(ServerId("srv-1"), event.serverId)
        assertEquals(6, event.mobilePlacesVersion)
        assertEquals(listOf("search", "app:$stampId"), event.mobilePlaces.map { it.key })

        assertNull(mapper.map(RealtimeSocketEvents.MobilePlacesUpdated, """{"serverId":"","mobilePlacesVersion":1,"mobilePlaces":[]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.MobilePlacesUpdated, """{"serverId":"srv-1","mobilePlacesVersion":-1,"mobilePlaces":[]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.MobilePlacesUpdated, """{"serverId":"srv-1","mobilePlacesVersion":"1","mobilePlaces":[]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.MobilePlacesUpdated, """{"serverId":"srv-1","mobilePlacesVersion":1}"""))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun storeHandlesFlagGatingOptimisticSaveResetConflictRollbackAndRealtime() =
        runTest {
            var now = 1_000L
            val enabledServers = mutableSetOf("srv-1")
            val source = FakeMobilePlacesDataSource()
            val store =
                SharedMobileRailPlacesStore(
                    dataSource = source,
                    scope = backgroundScope,
                    nowMs = { now },
                    isServerEnabled = { it in enabledServers },
                )
            val stampApp = RaftRailPlaceApp(stampId, "Stamp", "/api/integration-logos/stamp.webp", "https://stamp.build")
            val initial =
                RaftMobilePlacesSnapshot(
                    mobilePlaces =
                        listOf(
                            RaftRailPlace.builtIn("chat"),
                            RaftRailPlace.builtIn("activity"),
                            RaftRailPlace.builtIn("tasks"),
                            RaftRailPlace.builtIn("search"),
                            RaftRailPlace.builtIn("artifacts"),
                            RaftRailPlace.app(stampApp),
                        ),
                    mobilePlacesVersion = 2,
                    placeableApps = listOf(stampApp),
                )

            // Disabled server ignores all writes, snapshots, and realtime events.
            store.setAccount("user-1")
            store.setActiveServer("srv-off")
            store.setSurfaceActive(true)
            runCurrent()
            assertEquals(0, source.readCalls.size)
            store.applySidebarOrderSnapshot("srv-off", initial)
            assertNull(store.state.value.byServer["srv-off"])
            store.applyRealtimeUpdated(MobilePlacesUpdated(ServerId("srv-off"), listOf(RaftRailPlace.builtIn("tasks")), 3))
            assertNull(store.state.value.byServer["srv-off"])
            assertEquals(RailPlacesSaveOutcome.Skipped, store.saveOrder("srv-off", listOf("tasks", "chat")))
            assertEquals(RailPlacesSaveOutcome.Skipped, store.reset("srv-off"))

            // Enabled server seeds from snapshot and handles realtime monotonicity.
            store.setActiveServer("srv-1")
            store.applySidebarOrderSnapshot("srv-1", initial)
            assertEquals(2, store.state.value.activeSnapshot?.mobilePlacesVersion)

            store.applyRealtimeUpdated(MobilePlacesUpdated(ServerId("srv-1"), listOf(RaftRailPlace.builtIn("apps")), 1))
            assertEquals(2, store.state.value.activeSnapshot?.mobilePlacesVersion)

            store.applyRealtimeUpdated(
                MobilePlacesUpdated(
                    ServerId("srv-1"),
                    listOf(
                        RaftRailPlace.builtIn("tasks"),
                        RaftRailPlace.builtIn("chat"),
                        RaftRailPlace.builtIn("activity"),
                        RaftRailPlace.builtIn("search"),
                        RaftRailPlace.builtIn("artifacts"),
                        RaftRailPlace.app(stampApp),
                    ),
                    3,
                ),
            )
            assertEquals(3, store.state.value.activeSnapshot?.mobilePlacesVersion)
            assertEquals("tasks", store.state.value.activeSnapshot?.mobilePlaces?.first()?.key)
            assertEquals(listOf(stampApp), store.state.value.activeSnapshot?.placeableApps)

            // Optimistic saveOrder preserves hidden artifacts & app:$stampId in place.
            val saveAnswer = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += saveAnswer
            val saveJob = async { store.saveOrder("srv-1", listOf("search", "tasks", "chat", "activity")) }
            runCurrent()
            assertEquals(
                listOf("search", "tasks", "chat", "activity", "artifacts", "app:$stampId"),
                store.state.value.activeSnapshot?.mobilePlaces?.map { it.key },
            )
            assertEquals(1, source.saveCalls.size)
            assertEquals(
                MobilePlacesPatchField.Set(listOf("search", "tasks", "chat", "activity", "artifacts", "app:$stampId")),
                source.saveCalls[0].mobilePlaces,
            )
            assertEquals(MobilePlacesPatchField.Unchanged, source.saveCalls[0].mobileBarCount)
            assertEquals(3, source.saveCalls[0].mobilePlacesVersion)
            saveAnswer.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces =
                            listOf(
                                RaftRailPlace.builtIn("search"),
                                RaftRailPlace.builtIn("tasks"),
                                RaftRailPlace.builtIn("chat"),
                                RaftRailPlace.builtIn("activity"),
                                RaftRailPlace.builtIn("artifacts"),
                                RaftRailPlace.app(stampApp),
                            ),
                        mobilePlacesVersion = 4,
                        placeableApps = listOf(stampApp),
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, saveJob.await())
            assertEquals(4, store.state.value.activeSnapshot?.mobilePlacesVersion)

            // 409 conflict adopts server list and emits Conflict effect.
            val conflictAnswer = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += conflictAnswer
            val conflictJob = async { store.saveOrder("srv-1", listOf("activity", "search", "tasks", "chat")) }
            runCurrent()
            conflictAnswer.complete(
                MobilePlacesSaveWireResult.Conflict(
                    payload =
                        MobilePlacesConflictPayload(
                            mobilePlacesVersion = 7,
                            mobilePlaces = listOf(RaftRailPlace.builtIn("chat"), RaftRailPlace.builtIn("tasks")),
                        ),
                    traceId = "trace-409",
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Conflict, conflictJob.await())
            assertEquals(7, store.state.value.activeSnapshot?.mobilePlacesVersion)
            assertEquals(listOf("chat", "tasks"), store.state.value.activeSnapshot?.mobilePlaces?.map { it.key })
            assertEquals(SharedRailPlacesEffect.Conflict("trace-409"), store.state.value.effect)
            store.consumeEffect()
            assertNull(store.state.value.effect)

            // Failed write rolls back optimistic state and emits SaveFailed.
            val failAnswer = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += failAnswer
            val failJob = async { store.saveOrder("srv-1", listOf("tasks", "chat")) }
            runCurrent()
            assertEquals(listOf("tasks", "chat"), store.state.value.activeSnapshot?.mobilePlaces?.map { it.key })
            failAnswer.complete(MobilePlacesSaveWireResult.Failed(ScreenError("mobile_places_http_500", retryable = true, traceId = "trace-500")))
            assertEquals(RailPlacesSaveOutcome.Failed, failJob.await())
            assertEquals(listOf("chat", "tasks"), store.state.value.activeSnapshot?.mobilePlaces?.map { it.key })
            assertEquals(SharedRailPlacesEffect.SaveFailed("trace-500"), store.state.value.effect)
            store.consumeEffect()

            // Reset sends explicit mobilePlaces = null.
            val resetAnswer = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += resetAnswer
            val resetJob = async { store.reset("srv-1") }
            runCurrent()
            assertEquals(MobilePlacesPatchField.Set<List<String>?>(null), source.saveCalls.last().mobilePlaces)
            assertEquals(MobilePlacesPatchField.Unchanged, source.saveCalls.last().mobileBarCount)
            assertEquals(7, source.saveCalls.last().mobilePlacesVersion)
            resetAnswer.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn),
                        mobilePlacesVersion = 8,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, resetJob.await())
            assertEquals(8, store.state.value.activeSnapshot?.mobilePlacesVersion)

            // Foreground lifecycle refresh reloads active enabled server.
            val foreground = MutableStateFlow(false)
            val lifecycleJob = store.followAppLifecycle(foreground)
            runCurrent()
            val readsBefore = source.readCalls.size
            now += 20_000L
            foreground.value = true
            runCurrent()
            assertEquals(readsBefore + 1, source.readCalls.size)
            lifecycleJob.cancel()
        }

    @Test
    fun dynamicPhoneTabBarFiltersVisibilitySkipsAppsAndPromotesServerPages() {
        val stampApp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build")
        val ordered =
            listOf(
                RaftRailPlace.app(stampApp),
                RaftRailPlace.builtIn("artifacts"),
                RaftRailPlace.builtIn("computers"),
                RaftRailPlace.builtIn("members"),
                RaftRailPlace.builtIn("apps"),
                RaftRailPlace.builtIn("chat"),
                RaftRailPlace.builtIn("activity"),
                RaftRailPlace.builtIn("tasks"),
                RaftRailPlace.builtIn("search"),
            )

        // Flag OFF: zero behavior change.
        assertEquals(
            AppShellPhoneBottomBarKeys,
            appShellDynamicPhoneTabKeys(enabled = false, mobilePlaces = ordered, artifactsEnabled = true, isGuest = false),
        )

        // Flag ON (member + artifacts ON): Phase 1 skips app:$stampId -> 4 promoted tabs + Server tab.
        val promotedKeys =
            appShellDynamicPhoneTabKeys(enabled = true, mobilePlaces = ordered, artifactsEnabled = true, isGuest = false)
        assertEquals(listOf("artifacts", "computers", "members", "apps", AppShellServerTabKey), promotedKeys)
        assertEquals("artifacts", appShellPhonePrimaryTabKey(promotedKeys))

        // Flag ON (member + artifacts OFF): artifacts skipped -> computers, members, apps, home + Server tab.
        assertEquals(
            listOf("computers", "members", "apps", "home", AppShellServerTabKey),
            appShellDynamicPhoneTabKeys(enabled = true, mobilePlaces = ordered, artifactsEnabled = false, isGuest = false),
        )

        // Flag ON (guest + artifacts ON): members/computers/apps hidden -> artifacts, home, activity, tasks + Server tab.
        assertEquals(
            listOf("artifacts", "home", "activity", "tasks", AppShellServerTabKey),
            appShellDynamicPhoneTabKeys(enabled = true, mobilePlaces = ordered, artifactsEnabled = true, isGuest = true),
        )

        // Flag ON (guest + artifacts OFF): only chat, activity, tasks, search remain visible.
        assertEquals(
            listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey),
            appShellDynamicPhoneTabKeys(enabled = true, mobilePlaces = ordered, artifactsEnabled = false, isGuest = true),
        )

        // Fewer than 4 visible built-ins: supports 1..4 places + Server tab; all-hidden falls back to default (>= 1).
        assertEquals(
            listOf("tasks", "home", AppShellServerTabKey),
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = listOf(RaftRailPlace.builtIn("tasks"), RaftRailPlace.builtIn("chat")),
                artifactsEnabled = false,
                isGuest = false,
            ),
        )
        assertEquals(
            listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey),
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = listOf(RaftRailPlace.app(stampApp), RaftRailPlace.builtIn("artifacts")),
                artifactsEnabled = false,
                isGuest = true,
            ),
        )

        // Promoted tabs behave as top-level bottom tabs (bar visible, no Back, selected on bar, attention dots).
        for (tab in listOf("artifacts", "computers", "members", "apps")) {
            assertNull(appShellMoreChildBackTarget(tab, navRailActive = false, phoneTabKeys = promotedKeys), tab)
            assertTrue(appShellBottomTabsVisible(tab, selectedHomeDestination = null, navRailActive = false, phoneTabKeys = promotedKeys), tab)
            assertEquals(tab, appShellPhoneBottomBarSelectedKey(tab, phoneTabKeys = promotedKeys), tab)
            assertEquals(tab, appShellServerPageOrigin(tab, currentOrigin = null, phoneTabKeys = promotedKeys), tab)
        }
        // Settings (`more`) stays a pushed More child whose Back returns to slot 0 (`artifacts`) when no origin.
        assertEquals("artifacts", appShellMoreChildBackTarget("more", navRailActive = false, origin = null, phoneTabKeys = promotedKeys))
        assertFalse(appShellBottomTabsVisible("more", selectedHomeDestination = null, navRailActive = false, phoneTabKeys = promotedKeys))

        // Labels, icons, SF Symbols, Lucide assets, and Computers/Apps attention dots on dynamic phone bar.
        val tabs =
            appShellPhoneBottomTabs(
                selectedTab = "artifacts",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
                moreAttention = setOf(RaftMoreAttention.Computers, RaftMoreAttention.AppsReview),
                orderedTabKeys = promotedKeys,
                artifactsLabel = "Artifacts",
                membersLabel = "Members",
                computersLabel = "Computers",
                appsLabel = "Apps",
            )
        assertEquals(listOf("Artifacts", "Computers", "Members", "Apps", "More"), tabs.map { it.label })
        assertEquals(
            listOf(RaftLucideIconName.Artifact, RaftLucideIconName.Monitor, RaftLucideIconName.Users, RaftLucideIconName.Blocks, RaftLucideIconName.Ellipsis),
            tabs.map { it.iconName },
        )
        assertTrue(tabs.single { it.key == "artifacts" }.selected)
        assertTrue(tabs.single { it.key == "computers" }.attentionDot)
        assertTrue(tabs.single { it.key == "apps" }.attentionDot)

        val nativeState = raftNativeTabBarState(tabs, visible = true)
        assertEquals("artifacts", nativeState.selectedKey)
        assertEquals(
            listOf("doc.text", "desktopcomputer", "person.2", "square.grid.2x2", "ellipsis"),
            nativeState.items.map { it.systemImageName },
        )
        assertEquals(
            listOf("lucide-artifact", "lucide-monitor", "lucide-users", "lucide-blocks", "lucide-ellipsis"),
            nativeState.items.map { it.imageAssetName },
        )
        assertTrue(nativeState.items.single { it.key == "computers" }.attentionDot)
        assertTrue(nativeState.items.single { it.key == "apps" }.attentionDot)

        // When Home/Activity/Tasks/Search are moved off the bar, they appear in the Server places grid (Settings lives in action rows).
        val menuEntries =
            appShellMobileServerMenuEntries(
                mobilePlaces = ordered,
                phoneTabKeys = promotedKeys,
                wide = false,
                guest = false,
                artifacts = true,
            )
        assertEquals(
            listOf(
                RaftServerMenuEntry.Home,
                RaftServerMenuEntry.Activity,
                RaftServerMenuEntry.Tasks,
                RaftServerMenuEntry.Search,
            ),
            menuEntries,
        )
        assertFalse(RaftServerMenuEntry.Settings in menuEntries)
        assertEquals(
            emptyList(),
            appShellMobileServerMenuEntries(ordered, promotedKeys, wide = true, guest = false, artifacts = true),
        )

        // Shrinking tab bar down to 1, 2, or 3 place tabs (+ Server tab) projects remaining visible places into the grid.
        for (count in 1..3) {
            val reducedTabKeys =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = ordered,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = count,
                )
            assertEquals(count + 1, reducedTabKeys.size)
            assertEquals(AppShellServerTabKey, reducedTabKeys.last())
            val reducedMenuEntries =
                appShellMobileServerMenuEntries(ordered, reducedTabKeys, wide = false, guest = false, artifacts = true)
            assertEquals(8 - count, reducedMenuEntries.size)
            assertFalse(RaftServerMenuEntry.Settings in reducedMenuEntries)
        }

        // Android Back when Home is not first: returns to slot 0 (`artifacts`) and leaves app from slot 0.
        val roots = appShellTabHistoryRoots(navRailActive = false, phoneTabKeys = promotedKeys)
        assertEquals(setOf("artifacts", "computers", "members", "apps"), roots)
        assertEquals("artifacts", AppShellTabHistory().backTarget(current = "computers", roots = roots, primaryTab = "artifacts"))
        assertNull(AppShellTabHistory().backTarget(current = "artifacts", roots = roots, primaryTab = "artifacts"))

        // Current default platform cap stays 4, while appShellDynamicPhoneTabKeys cleanly supports arbitrary caps (e.g. 5 places + Server).
        assertEquals(4, build.raft.app.shell.appShellPhoneMaxPlaceTabs(isAndroid = true))
        assertEquals(4, build.raft.app.shell.appShellPhoneMaxPlaceTabs(isAndroid = false))
        val fiveTabKeys =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = ordered,
                artifactsEnabled = true,
                isGuest = false,
                maxPlaceTabs = 5,
            )
        assertEquals(
            listOf("artifacts", "computers", "members", "apps", "home", AppShellServerTabKey),
            fiveTabKeys,
        )
        assertEquals(
            listOf(
                RaftServerMenuEntry.Activity,
                RaftServerMenuEntry.Tasks,
                RaftServerMenuEntry.Search,
            ),
            appShellMobileServerMenuEntries(ordered, fiveTabKeys, wide = false, guest = false, artifacts = true),
        )

        // Unfolding foldable while on a promoted phone page hands off to the wide rail's inline page.
        assertEquals(AppShellRailArtifactsKey, appShellPromotedPhoneTabMovesToRailInline("artifacts", navRailActive = true))
        assertEquals(AppShellRailComputersKey, appShellPromotedPhoneTabMovesToRailInline("computers", navRailActive = true))
        assertEquals(AppShellRailAppsKey, appShellPromotedPhoneTabMovesToRailInline("apps", navRailActive = true))
        assertNull(appShellPromotedPhoneTabMovesToRailInline("artifacts", navRailActive = false))
    }

    @Test
    fun nativeTabletRailReadsMobilePlacesWhileDesktopAlwaysIgnoresMobilePlaces() =
        runTest {
            // Always ON on Android/iOS (`isDesktop = false`) for non-blank serverId, ALWAYS OFF on Desktop (`isDesktop = true`).
            assertTrue(appShellTabBarPlacesEnabled("srv-1", isDesktop = false))
            assertFalse(appShellTabBarPlacesEnabled("srv-1", isDesktop = true))
            assertFalse(appShellTabBarPlacesEnabled(null, isDesktop = false))
            assertFalse(appShellTabBarPlacesEnabled("   ", isDesktop = false))

            val stampApp = RaftRailPlaceApp(stampId, "Stamp", null, "https://stamp.build")
            val builtInItems =
                listOf("home", "activity", "tasks", "artifacts", "members", "computers", "apps").map { key ->
                    RaftBottomTabItemPayload(key = key, label = key, iconName = RaftLucideIconName.Circle, selected = key == "home")
                }
            val searchItem =
                RaftBottomTabItemPayload(key = AppShellRailSearchKey, label = "Search", iconName = RaftLucideIconName.Search)
            val mobileSnapshot =
                RaftMobilePlacesSnapshot(
                    mobilePlaces =
                        listOf(
                            RaftRailPlace.builtIn("tasks"),
                            RaftRailPlace.builtIn("search"),
                            RaftRailPlace.app(stampApp),
                            RaftRailPlace.builtIn("artifacts"),
                            RaftRailPlace.builtIn("chat"),
                            RaftRailPlace.builtIn("activity"),
                            RaftRailPlace.builtIn("members"),
                            RaftRailPlace.builtIn("computers"),
                            RaftRailPlace.builtIn("apps"),
                        ),
                    mobilePlacesVersion = 3,
                    placeableApps = listOf(stampApp),
                )
            val desktopSnapshot =
                RaftRailPlacesSnapshot(
                    places = listOf(RaftRailPlace.builtIn("apps"), RaftRailPlace.app(stampApp), RaftRailPlace.builtIn("tasks")),
                    placesVersion = 2,
                    placeableApps = listOf(stampApp),
                )

            // Native tablet/foldable rail reads mobilePlaces (skipping `app:`). Search is in the rail only without the top bar.
            fun tabletRail(railWithoutTopBar: Boolean) =
                appShellResolvedRailItems(
                    useNativeMobileRailPlaces = true,
                    railWithoutTopBar = railWithoutTopBar,
                    baseRailItems = builtInItems,
                    searchLabel = "Search",
                    railInlineSecondaryDestination = null,
                    mobilePlacesSnapshot = mobileSnapshot,
                    artifactsEnabled = true,
                    isGuest = false,
                    desktopRailPlacesSnapshot = desktopSnapshot,
                    railTabOrder = emptyList(),
                    resolveIconUrl = { it },
                )
            assertEquals(
                listOf("tasks", AppShellRailSearchKey, "artifacts", "home", "activity", "members", "computers", "apps"),
                tabletRail(railWithoutTopBar = true).map { it.key },
            )
            assertEquals(
                listOf("tasks", "artifacts", "home", "activity", "members", "computers", "apps"),
                tabletRail(railWithoutTopBar = false).map { it.key },
            )

            // Native tablet rail for guest hides members/computers/apps.
            val guestTabletRail =
                projectNativeTabletRailItemsFromMobilePlaces(
                    builtInItems = builtInItems,
                    searchItem = searchItem,
                    mobilePlaces = mobileSnapshot.mobilePlaces,
                    artifactsEnabled = false,
                    isGuest = true,
                )
            assertEquals(listOf("tasks", AppShellRailSearchKey, "home", "activity"), guestTabletRail.map { it.key })

            // Desktop Compose NEVER reads mobilePlaces: reads desktop `places` (`rail_places_v0`) untouched.
            val desktopRail =
                appShellResolvedRailItems(
                    useNativeMobileRailPlaces = false,
                    railWithoutTopBar = false,
                    baseRailItems = builtInItems,
                    searchLabel = "Search",
                    railInlineSecondaryDestination = null,
                    mobilePlacesSnapshot = mobileSnapshot,
                    artifactsEnabled = true,
                    isGuest = false,
                    desktopRailPlacesSnapshot = desktopSnapshot,
                    railTabOrder = emptyList(),
                    resolveIconUrl = { it },
                )
            assertEquals(listOf("home", "activity", "apps", "app:$stampId", "tasks"), desktopRail.map { it.key })
        }

    @Test
    fun mobilePhoneTabCountStorePersistsUnclampedPreferenceAndSyncedVersionAndClampsOnlyAtReadTime() {
        val prefs = InMemoryRaftKeyValueStore()
        val firstSession = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 100L })
        val androidMax = build.raft.app.shell.appShellPhoneMaxPlaceTabs(isAndroid = true)
        val iosMax = build.raft.app.shell.appShellPhoneMaxPlaceTabs(isAndroid = false)
        assertEquals(4, androidMax)
        assertEquals(4, iosMax)

        // Default is 4 when nothing is stored.
        assertEquals(4, firstSession.tabCount("acc-1", "srv-1", maxCount = androidMax))
        assertEquals(4, firstSession.tabCount("acc-1", "srv-1", maxCount = iosMax))
        assertNull(firstSession.storedCount("acc-1", "srv-1"))
        assertNull(firstSession.syncedVersion("acc-1", "srv-1"))

        // Shrinking to 1, 2, or 3 persists cleanly across restart on both Android and iOS.
        for (reduced in listOf(3, 2, 1)) {
            firstSession.setTabCount("acc-1", "srv-1", count = reduced)
            val reopened = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 150L })
            assertEquals(reduced, reopened.storedCount("acc-1", "srv-1"))
            assertEquals(reduced, reopened.tabCount("acc-1", "srv-1", maxCount = androidMax))
            assertEquals(reduced, reopened.tabCount("acc-1", "srv-1", maxCount = iosMax))
            assertEquals(4, reopened.tabCount("acc-2", "srv-1", maxCount = iosMax))
        }

        // Clamps values below 1 to 1 and above wire max 50 to 50, while keeping 5 unclamped in storage!
        firstSession.setTabCount("acc-1", "srv-1", count = 0)
        assertEquals(1, MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 160L }).storedCount("acc-1", "srv-1"))
        firstSession.setTabCount("acc-1", "srv-1", count = 5)
        val afterFive = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 165L })
        assertEquals(5, afterFive.storedCount("acc-1", "srv-1"))
        assertEquals(4, afterFive.tabCount("acc-1", "srv-1", maxCount = 4))
        assertEquals(5, afterFive.tabCount("acc-1", "srv-1", maxCount = 5))
        firstSession.setTabCount("acc-1", "srv-1", count = 99)
        assertEquals(50, MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 168L }).storedCount("acc-1", "srv-1"))

        // Backward-compatible v1 JSON codec: legacy {"v":1,"count":3/5} and new syncedVersion records.
        assertEquals(
            MobilePhoneTabCountRecord(count = 3, syncedVersion = null),
            decodeMobilePhoneTabCountRecord("""{"v":1,"count":3}"""),
        )
        assertEquals(
            MobilePhoneTabCountRecord(count = 5, syncedVersion = null),
            decodeMobilePhoneTabCountRecord("""{"v":1,"count":5}"""),
        )
        assertEquals(
            MobilePhoneTabCountRecord(count = 5, syncedVersion = 7),
            decodeMobilePhoneTabCountRecord(encodeMobilePhoneTabCountRecord(MobilePhoneTabCountRecord(count = 5, syncedVersion = 7))),
        )
        assertEquals(
            MobilePhoneTabCountRecord(count = null, syncedVersion = 8),
            decodeMobilePhoneTabCountRecord(encodeMobilePhoneTabCountRecord(MobilePhoneTabCountRecord(count = null, syncedVersion = 8))),
        )
        assertNull(decodeMobilePhoneTabCountRecord("""{"v":2,"count":3}"""))
        assertNull(decodeMobilePhoneTabCountRecord("""{"v":1,"count":0}"""))
        assertNull(decodeMobilePhoneTabCountRecord("""{"v":1,"count":"5"}"""))

        // Legacy persisted count = 5 from disk is preserved unclamped and clamped only at display/read time.
        prefs.putString(
            build.raft.app.shell.mobilePhoneTabCountStorageKey("acc-1", "srv-legacy"),
            build.raft.app.shell.encodeMobilePhoneTabCount(5),
        )
        val afterLegacyUpgrade = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 170L })
        assertEquals(5, afterLegacyUpgrade.storedCount("acc-1", "srv-legacy"))
        assertNull(afterLegacyUpgrade.syncedVersion("acc-1", "srv-legacy"))
        assertEquals(4, afterLegacyUpgrade.tabCount("acc-1", "srv-legacy", maxCount = 4))
        assertEquals(5, afterLegacyUpgrade.tabCount("acc-1", "srv-legacy", maxCount = 5))

        // Persisting reduced counts per server survives restart, reset clears one server, dropServer clears the other.
        afterLegacyUpgrade.setTabCount("acc-1", "srv-1", count = 2)
        afterLegacyUpgrade.setTabCount("acc-1", "srv-2", count = 3)
        val afterRestart = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 200L })
        assertEquals(2, afterRestart.tabCount("acc-1", "srv-1", maxCount = androidMax))
        assertEquals(3, afterRestart.tabCount("acc-1", "srv-2", maxCount = androidMax))
        assertEquals(4, afterRestart.tabCount("acc-2", "srv-1", maxCount = androidMax))

        // Reset restores default 4 on disk and in memory without touching srv-2 (preserving syncedVersion if any).
        afterRestart.syncFromServer("acc-1", "srv-1", count = 2, syncedVersion = 6)
        afterRestart.resetServer("acc-1", "srv-1")
        val afterReset = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 300L })
        assertNull(afterReset.storedCount("acc-1", "srv-1"))
        assertEquals(6, afterReset.syncedVersion("acc-1", "srv-1"))
        assertEquals(4, afterReset.tabCount("acc-1", "srv-1", maxCount = androidMax))
        assertEquals(3, afterReset.tabCount("acc-1", "srv-2", maxCount = androidMax))

        // Dropping srv-2 wipes its stored tab count and syncedVersion completely.
        afterReset.dropServer("srv-2", "acc-1")
        val afterDrop = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 400L })
        assertNull(afterDrop.record("acc-1", "srv-2"))
        assertEquals(4, afterDrop.tabCount("acc-1", "srv-2", maxCount = androidMax))
    }

    @Test
    fun phonePrimaryTabDefaultAppliesOnlyOnInitialSessionAndNeverOverridesServerSwitch() {
        // Initial launch before any default has applied: once the snapshot loads, apply 1st tab.
        assertFalse(
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = false,
                appliedDefaultServerId = null,
                serverId = "srv-a",
                hasExplicitInitialTab = false,
                userPickedTabServerId = null,
            ),
        )
        assertTrue(
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = true,
                appliedDefaultServerId = null,
                serverId = "srv-a",
                hasExplicitInitialTab = false,
                userPickedTabServerId = null,
            ),
        )

        // Switching servers in place after initial landing (e.g. while on Activity tab) must NOT
        // snap back to the new server's primary tab (Home).
        assertFalse(
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = true,
                appliedDefaultServerId = "srv-a",
                serverId = "srv-b",
                hasExplicitInitialTab = false,
                userPickedTabServerId = "srv-a",
            ),
        )

        // Switching from a server where mobile places was OFF (appliedDefaultServerId == null) to
        // a server where mobile places is ON via server menu marks userPickedTabServerId = srv-b,
        // so it still preserves Activity instead of jumping back to Home.
        assertFalse(
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = true,
                appliedDefaultServerId = null,
                serverId = "srv-b",
                hasExplicitInitialTab = false,
                userPickedTabServerId = "srv-b",
            ),
        )

        // Explicit deep-link / launch tab is never overridden either.
        assertFalse(
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = true,
                appliedDefaultServerId = null,
                serverId = "srv-a",
                hasExplicitInitialTab = true,
                userPickedTabServerId = null,
            ),
        )
    }

    @Test
    fun mobileRailPlacesStoreUsableAppOnResolvesInstalledAppByOriginOnlyWhenEnabled() = runTest {
        val stampApp = RaftRailPlaceApp(stampId, "Stamp", "/api/integration-logos/stamp.webp", "https://stamp.build/home")
        val dataSource = FakeMobilePlacesDataSource()
        var enabled = true
        val store =
            SharedMobileRailPlacesStore(
                dataSource = dataSource,
                scope = backgroundScope,
                isServerEnabled = { enabled },
            )
        store.setAccount("acc-1")
        store.setActiveServer("srv-1")
        store.applySidebarOrderSnapshot(
            serverId = "srv-1",
            snapshot =
                RaftMobilePlacesSnapshot(
                    mobilePlaces = listOf(RaftRailPlace.builtIn("chat")),
                    mobilePlacesVersion = 1,
                    placeableApps = listOf(stampApp),
                ),
        )

        assertEquals(stampApp, store.usableAppOn("srv-1", "https://stamp.build"))
        assertEquals(stampApp, store.usableAppOn("srv-1", "HTTPS://STAMP.BUILD:443/pulls/42"))
        assertNull(store.usableAppOn("srv-1", "https://other.example"))
        assertNull(store.usableAppOn("srv-2", "https://stamp.build"))

        enabled = false
        assertNull(store.usableAppOn("srv-1", "https://stamp.build"))
    }

    @Test
    fun realtimeMapperParsesRailPlacesAppsChangedAndMobileBarCountStrictly() {
        val mapper = RealtimeEventMapper()
        assertEquals("rail_places:apps_changed", RealtimeSocketEvents.RailPlacesAppsChanged)
        assertTrue(RealtimeSocketEvents.RailPlacesAppsChanged in RealtimeSocketEvents.ServerWireEvents)

        val appsChanged = assertIs<RailPlacesAppsChanged>(
            mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{"serverId":"srv-42"}"""),
        )
        assertEquals(ServerId("srv-42"), appsChanged.serverId)
        assertNull(mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{"serverId":""}"""))
        assertNull(mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{"serverId":"   "}"""))
        assertNull(mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{"serverId":123}"""))
        assertNull(mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{"serverId":null}"""))
        assertNull(mapper.map(RealtimeSocketEvents.RailPlacesAppsChanged, """{}"""))

        // Any whole positive integer >= 1 is accepted (clamped to wire max 50, never dropped to null).
        for ((wire, expected) in listOf(1 to 1, 4 to 4, 5 to 5, 12 to 12, 50 to 50, 51 to 50, 999 to 50)) {
            val mapped = assertIs<MobilePlacesUpdated>(
                mapper.map(
                    RealtimeSocketEvents.MobilePlacesUpdated,
                    """{"serverId":"srv-1","mobilePlacesVersion":4,"mobileBarCount":$wire,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                ),
            )
            assertEquals(expected, mapped.mobileBarCount, "Expected wire mobileBarCount=$wire to parse as $expected")
            assertTrue(mapped.serverSupportsMobileBarCount, "Expected wire mobileBarCount=$wire to mark serverSupportsMobileBarCount=true")
        }
        val explicitNull = assertIs<MobilePlacesUpdated>(
            mapper.map(
                RealtimeSocketEvents.MobilePlacesUpdated,
                """{"serverId":"srv-1","mobilePlacesVersion":5,"mobileBarCount":null,"mobilePlaces":[]}""",
            ),
        )
        assertNull(explicitNull.mobileBarCount)
        assertTrue(explicitNull.serverSupportsMobileBarCount)

        // Pre-#17449 server omits "mobileBarCount" completely.
        val omittedBarCount = assertIs<MobilePlacesUpdated>(
            mapper.map(
                RealtimeSocketEvents.MobilePlacesUpdated,
                """{"serverId":"srv-1","mobilePlacesVersion":5,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
            ),
        )
        assertNull(omittedBarCount.mobileBarCount)
        assertFalse(omittedBarCount.serverSupportsMobileBarCount)

        // Invalid mobileBarCount values (<= 0, float, string, bool, object) are ignored safely as null without dropping the event.
        for (invalid in listOf("0", "-1", "2.5", "5.0", "\"3\"", "\"5\"", "true", "{}")) {
            val mapped = assertIs<MobilePlacesUpdated>(
                mapper.map(
                    RealtimeSocketEvents.MobilePlacesUpdated,
                    """{"serverId":"srv-1","mobilePlacesVersion":6,"mobileBarCount":$invalid,"mobilePlaces":[{"kind":"built_in","key":"tasks"}]}""",
                ),
            )
            assertNull(mapped.mobileBarCount, "Expected invalid mobileBarCount=$invalid to parse as null")
            assertFalse(mapped.serverSupportsMobileBarCount, "Expected invalid mobileBarCount=$invalid to mark serverSupportsMobileBarCount=false")
            assertEquals(listOf("tasks"), mapped.mobilePlaces.map { it.key })
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun mobileBarCountWirePatchConflictRollbackAppsChangedAndServerSwitchSync() =
        runTest {
            // Direct helper checks for slock#17482 wire contract (min=1, default=4, wireMax=50).
            assertEquals(1, RaftMobileBarCountMin)
            assertEquals(4, RaftMobileBarCountDefault)
            assertEquals(50, RaftMobileBarCountWireMax)
            assertEquals(1, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("1")))
            assertEquals(4, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("4")))
            assertEquals(5, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("5")))
            assertEquals(50, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("50")))
            assertEquals(50, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("51")))
            assertEquals(50, parseRaftMobileBarCountOrNull(Json.parseToJsonElement("100000")))
            assertNull(parseRaftMobileBarCountOrNull(Json.parseToJsonElement("0")))
            assertNull(parseRaftMobileBarCountOrNull(Json.parseToJsonElement("-1")))
            assertNull(parseRaftMobileBarCountOrNull(Json.parseToJsonElement("\"5\"")))
            assertNull(parseRaftMobileBarCountOrNull(Json.parseToJsonElement("5.5")))
            assertNull(parseRaftMobileBarCountOrNull(Json.parseToJsonElement("true")))
            assertNull(parseRaftMobileBarCountOrNull(JsonNull))
            assertNull(parseRaftMobileBarCountOrNull(null))
            assertTrue(hasRaftMobileBarCountField(JsonNull))
            assertTrue(hasRaftMobileBarCountField(Json.parseToJsonElement("1")))
            assertTrue(hasRaftMobileBarCountField(Json.parseToJsonElement("5")))
            assertTrue(hasRaftMobileBarCountField(Json.parseToJsonElement("50")))
            assertTrue(hasRaftMobileBarCountField(Json.parseToJsonElement("51")))
            assertFalse(hasRaftMobileBarCountField(null))
            assertFalse(hasRaftMobileBarCountField(Json.parseToJsonElement("0")))
            assertFalse(hasRaftMobileBarCountField(Json.parseToJsonElement("\"5\"")))

            // GET / 409 / PATCH wire contract for mobileBarCount.
            val getWithCount =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":3,"mobileBarCount":5,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                    ),
                )
            assertEquals(5, getWithCount.mobileBarCount)
            assertTrue(getWithCount.serverSupportsMobileBarCount)
            assertEquals(5, getWithCount.confirmedMobileBarCount)
            val getClampedHigh =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":3,"mobileBarCount":75,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                    ),
                )
            assertEquals(50, getClampedHigh.mobileBarCount)
            assertTrue(getClampedHigh.serverSupportsMobileBarCount)
            val getExplicitNull =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":3,"mobileBarCount":null,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                    ),
                )
            assertNull(getExplicitNull.mobileBarCount)
            assertTrue(getExplicitNull.serverSupportsMobileBarCount)
            assertNull(getExplicitNull.confirmedMobileBarCount)
            val getOmittedCount =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":3,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                    ),
                )
            assertNull(getOmittedCount.mobileBarCount)
            assertFalse(getOmittedCount.serverSupportsMobileBarCount)
            assertNull(getOmittedCount.confirmedMobileBarCount)
            val getInvalidCount =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":3,"mobileBarCount":0,"mobilePlaces":[{"kind":"built_in","key":"chat"}]}""",
                    ),
                )
            assertNull(getInvalidCount.mobileBarCount)
            assertFalse(getInvalidCount.serverSupportsMobileBarCount)

            val conflictWithCount =
                assertNotNull(
                    parseRaftMobilePlacesConflictBody(
                        """{"code":"MOBILE_PLACES_VERSION_CONFLICT","mobilePlacesVersion":9,"mobileBarCount":5,"mobilePlaces":[{"kind":"built_in","key":"tasks"}]}""",
                    ),
                )
            assertEquals(9, conflictWithCount.mobilePlacesVersion)
            assertEquals(5, conflictWithCount.mobileBarCount)
            assertTrue(conflictWithCount.serverSupportsMobileBarCount)
            val conflictOmittedCount =
                assertNotNull(
                    parseRaftMobilePlacesConflictBody(
                        """{"code":"MOBILE_PLACES_VERSION_CONFLICT","mobilePlacesVersion":9,"mobilePlaces":[{"kind":"built_in","key":"tasks"}]}""",
                    ),
                )
            assertNull(conflictOmittedCount.mobileBarCount)
            assertFalse(conflictOmittedCount.serverSupportsMobileBarCount)

            // List-only PATCH omits mobileBarCount.
            val listOnly = Json.parseToJsonElement(buildRaftMobilePlacesUpdateBody(listOf("chat", "tasks"), 2)).jsonObject
            assertTrue("mobilePlaces" in listOnly)
            assertFalse("mobileBarCount" in listOnly)

            // Count-only PATCH preserves 5 and clamps only at wire bounds 1..50.
            val countOnlyFive =
                Json.parseToJsonElement(
                    buildRaftMobilePlacesPatchBody(
                        mobilePlaces = MobilePlacesPatchField.Unchanged,
                        mobileBarCount = MobilePlacesPatchField.Set(5),
                        mobilePlacesVersion = 2,
                    ),
                ).jsonObject
            assertFalse("mobilePlaces" in countOnlyFive)
            assertEquals("5", countOnlyFive["mobileBarCount"].toString())
            assertEquals("2", countOnlyFive["mobilePlacesVersion"].toString())

            val clampedHigh =
                Json.parseToJsonElement(
                    buildRaftMobilePlacesPatchBody(
                        mobileBarCount = MobilePlacesPatchField.Set(99),
                        mobilePlacesVersion = 2,
                    ),
                ).jsonObject
            assertEquals("50", clampedHigh["mobileBarCount"].toString())

            val clampedLow =
                Json.parseToJsonElement(
                    buildRaftMobilePlacesPatchBody(
                        mobileBarCount = MobilePlacesPatchField.Set(0),
                        mobilePlacesVersion = 2,
                    ),
                ).jsonObject
            assertEquals("1", clampedLow["mobileBarCount"].toString())

            val clearCountOnly =
                Json.parseToJsonElement(
                    buildRaftMobilePlacesPatchBody(
                        mobileBarCount = MobilePlacesPatchField.Set(null),
                        mobilePlacesVersion = 2,
                    ),
                ).jsonObject
            assertEquals(JsonNull, clearCountOnly["mobileBarCount"])

            // Both mobilePlaces and mobileBarCount in one PATCH.
            val both =
                Json.parseToJsonElement(
                    buildRaftMobilePlacesUpdateBody(
                        mobilePlaces = listOf("tasks", "chat"),
                        mobilePlacesVersion = 4,
                        mobileBarCount = MobilePlacesPatchField.Set(3),
                    ),
                ).jsonObject
            assertEquals(2, both["mobilePlaces"]?.jsonArray?.size)
            assertEquals("3", both["mobileBarCount"].toString())

            // Store behavior: count-only, combined write preserving 5 (clamping >50 -> 50), conflict, rollback, reset, apps_changed, server switch.
            val stampApp = RaftRailPlaceApp(stampId, "Stamp", "/stamp.png", "https://stamp.build")
            val vaultApp = RaftRailPlaceApp(vaultId, "Vault", null, "https://vault.example.test")
            val enabledServers = mutableSetOf("srv-1", "srv-2")
            val source = FakeMobilePlacesDataSource()
            val store =
                SharedMobileRailPlacesStore(
                    dataSource = source,
                    scope = backgroundScope,
                    isServerEnabled = { it in enabledServers },
                )
            store.setAccount("user-1")
            store.setSurfaceActive(true)
            store.setActiveServer("srv-1")
            store.applySidebarOrderSnapshot(
                "srv-1",
                RaftMobilePlacesSnapshot(
                    mobilePlaces = listOf(RaftRailPlace.builtIn("chat"), RaftRailPlace.builtIn("tasks"), RaftRailPlace.app(stampApp)),
                    mobilePlacesVersion = 2,
                    placeableApps = listOf(stampApp),
                    mobileBarCount = 4,
                ),
            )
            runCurrent()

            // Combined list + count write preserves 5 on wire and updates optimistically.
            val saveBoth = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += saveBoth
            val saveBothJob = async { store.saveOrder("srv-1", listOf("tasks", "chat", "app:$stampId"), MobilePlacesPatchField.Set(5)) }
            runCurrent()
            assertEquals(MobilePlacesPatchField.Set(5), source.saveCalls.last().mobileBarCount)
            assertEquals(5, store.state.value.activeSnapshot?.mobileBarCount)
            saveBoth.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = listOf(RaftRailPlace.builtIn("tasks"), RaftRailPlace.builtIn("chat"), RaftRailPlace.app(stampApp)),
                        mobilePlacesVersion = 3,
                        placeableApps = listOf(stampApp),
                        mobileBarCount = 5,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, saveBothJob.await())
            assertEquals(5, store.state.value.activeSnapshot?.mobileBarCount)

            // Wire clamp caps counts > 50 to 50.
            val saveClamped = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += saveClamped
            val saveClampedJob = async { store.saveBarCount("srv-1", 60) }
            runCurrent()
            assertEquals(MobilePlacesPatchField.Set(50), source.saveCalls.last().mobileBarCount)
            saveClamped.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = listOf(RaftRailPlace.builtIn("tasks"), RaftRailPlace.builtIn("chat"), RaftRailPlace.app(stampApp)),
                        mobilePlacesVersion = 4,
                        placeableApps = listOf(stampApp),
                        mobileBarCount = 50,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, saveClampedJob.await())

            // Count-only write sends Unchanged list + Set(2) barCount.
            val saveCount = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += saveCount
            val saveCountJob = async { store.saveBarCount("srv-1", 2) }
            runCurrent()
            assertEquals(MobilePlacesPatchField.Unchanged, source.saveCalls.last().mobilePlaces)
            assertEquals(MobilePlacesPatchField.Set(2), source.saveCalls.last().mobileBarCount)
            assertEquals(2, store.state.value.activeSnapshot?.mobileBarCount)
            saveCount.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = listOf(RaftRailPlace.builtIn("tasks"), RaftRailPlace.builtIn("chat"), RaftRailPlace.app(stampApp)),
                        mobilePlacesVersion = 5,
                        placeableApps = listOf(stampApp),
                        mobileBarCount = 2,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, saveCountJob.await())
            assertEquals(2, store.state.value.activeSnapshot?.mobileBarCount)

            // 409 conflict adopts BOTH server mobilePlaces and server mobileBarCount.
            val conflictResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += conflictResp
            val conflictJob = async { store.saveBarCount("srv-1", 1) }
            runCurrent()
            conflictResp.complete(
                MobilePlacesSaveWireResult.Conflict(
                    payload =
                        MobilePlacesConflictPayload(
                            mobilePlacesVersion = 6,
                            mobilePlaces = listOf(RaftRailPlace.builtIn("chat"), RaftRailPlace.builtIn("activity")),
                            mobileBarCount = 3,
                        ),
                    traceId = "t-409",
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Conflict, conflictJob.await())
            assertEquals(6, store.state.value.activeSnapshot?.mobilePlacesVersion)
            assertEquals(3, store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(listOf("chat", "activity"), store.state.value.activeSnapshot?.mobilePlaces?.map { it.key })

            // Failed write rolls back BOTH mobilePlaces and mobileBarCount.
            val failResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += failResp
            val failJob = async { store.saveOrder("srv-1", listOf("activity", "chat"), MobilePlacesPatchField.Set(1)) }
            runCurrent()
            assertEquals(1, store.state.value.activeSnapshot?.mobileBarCount)
            failResp.complete(MobilePlacesSaveWireResult.Failed(ScreenError("mobile_places_http_500", retryable = true, traceId = "t-500")))
            assertEquals(RailPlacesSaveOutcome.Failed, failJob.await())
            assertEquals(3, store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(listOf("chat", "activity"), store.state.value.activeSnapshot?.mobilePlaces?.map { it.key })

            // Reset clears mobileBarCount optimistically and on server answer.
            val resetResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += resetResp
            val resetJob = async { store.reset("srv-1") }
            runCurrent()
            assertNull(store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(3, store.state.value.activeSnapshot?.confirmedMobileBarCount)
            resetResp.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + RaftRailPlace.app(stampApp),
                        mobilePlacesVersion = 7,
                        placeableApps = listOf(stampApp),
                        mobileBarCount = null,
                        serverSupportsMobileBarCount = true,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, resetJob.await())
            assertNull(store.state.value.activeSnapshot?.mobileBarCount)
            assertTrue(store.state.value.activeSnapshot?.serverSupportsMobileBarCount == true)
            assertNull(store.state.value.activeSnapshot?.confirmedMobileBarCount)

            // mobile_places:updated applies mobileBarCount live.
            store.applyRealtimeUpdated(
                MobilePlacesUpdated(
                    serverId = ServerId("srv-1"),
                    mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + RaftRailPlace.app(stampApp),
                    mobilePlacesVersion = 8,
                    mobileBarCount = 2,
                ),
            )
            assertEquals(2, store.state.value.activeSnapshot?.mobileBarCount)

            // rail_places:apps_changed triggers re-read even when mobilePlacesVersion stays unchanged (app added/removed).
            val readsBeforeAppsChanged = source.readCalls.size
            source.nextReadResult =
                DataResult.Content(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + RaftRailPlace.app(vaultApp),
                        mobilePlacesVersion = 8,
                        placeableApps = listOf(vaultApp),
                        mobileBarCount = 2,
                    ),
                )
            store.onRailPlacesAppsChanged("srv-1")
            runCurrent()
            assertEquals(readsBeforeAppsChanged + 1, source.readCalls.size)
            assertEquals(listOf(vaultId), store.state.value.activeSnapshot?.placeableApps?.map { it.clientId })
            assertEquals("app:$vaultId", store.state.value.activeSnapshot?.mobilePlaces?.last()?.key)

            // Disabled server ignores rail_places:apps_changed.
            store.onRailPlacesAppsChanged("srv-off")
            runCurrent()
            assertEquals(readsBeforeAppsChanged + 1, source.readCalls.size)

            // Switching srv-1 -> srv-2 -> srv-1 refreshes srv-1 again on return.
            val readsBeforeSwitch = source.readCalls.size
            store.setActiveServer("srv-2")
            runCurrent()
            assertEquals(readsBeforeSwitch + 1, source.readCalls.size)
            store.setActiveServer("srv-1")
            runCurrent()
            assertEquals(readsBeforeSwitch + 2, source.readCalls.size)
            assertEquals("srv-1", source.readCalls.last())
        }

    @Test
    fun monotonicVersionSyncPreservesUnclampedPreferenceHandlesColdRestartResetAndRejectsStaleSnapshots() {
        val prefs = InMemoryRaftKeyValueStore()
        val tabCountStore = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 100L })
        val defaultPlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)

        fun snap(
            version: Int,
            barCount: Int?,
            supportsBarCount: Boolean = true,
            confirmedBarCount: Int? = if (supportsBarCount) barCount else null,
        ): RaftMobilePlacesSnapshot =
            RaftMobilePlacesSnapshot(
                mobilePlaces = defaultPlaces,
                mobilePlacesVersion = version,
                mobileBarCount = barCount,
                serverSupportsMobileBarCount = supportsBarCount,
                confirmedMobileBarCount = confirmedBarCount,
            )

        // resolveEffectiveMobilePhoneTabCount clamps ONLY at display time (1..maxCount) and accepts 5 on wire.
        assertEquals(4, resolveEffectiveMobilePhoneTabCount(serverBarCount = null, localTabCount = 4, maxCount = 4))
        assertEquals(4, resolveEffectiveMobilePhoneTabCount(serverBarCount = null, localTabCount = 5, maxCount = 4))
        assertEquals(5, resolveEffectiveMobilePhoneTabCount(serverBarCount = null, localTabCount = 5, maxCount = 5))
        assertEquals(4, resolveEffectiveMobilePhoneTabCount(serverBarCount = 5, localTabCount = 2, maxCount = 4))
        assertEquals(5, resolveEffectiveMobilePhoneTabCount(serverBarCount = 5, localTabCount = 2, maxCount = 5))
        assertEquals(3, resolveEffectiveMobilePhoneTabCount(serverBarCount = 3, localTabCount = 5, maxCount = 4))

        // 1. Pre-migration local count (2) is preserved on first sync with #17449+ server returning null,
        //    AND syncedVersion is recorded so a subsequent strictly newer null DOES trigger reset.
        tabCountStore.setTabCount("acc-1", "srv-1", count = 2)
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 3, barCount = null))
        assertEquals(2, tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(3, tabCountStore.syncedVersion("acc-1", "srv-1"))
        assertEquals(2, tabCountStore.tabCount("acc-1", "srv-1", maxCount = 4))

        // Same or older version with null NEVER resets local count.
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 3, barCount = null))
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 2, barCount = null))
        assertEquals(2, tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(3, tabCountStore.syncedVersion("acc-1", "srv-1"))

        // Strictly newer version with null (remote reset) resets local count to default (null -> 4).
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 4, barCount = null))
        assertNull(tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(4, tabCountStore.syncedVersion("acc-1", "srv-1"))
        assertEquals(4, tabCountStore.tabCount("acc-1", "srv-1", maxCount = 4))

        // 2. Newer version with mobileBarCount = 5 stores unclamped 5 on disk (displays 4 on 4-cap, 5 on 5-cap).
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 5, barCount = 5))
        assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(5, tabCountStore.syncedVersion("acc-1", "srv-1"))
        assertEquals(4, tabCountStore.tabCount("acc-1", "srv-1", maxCount = 4))
        assertEquals(5, tabCountStore.tabCount("acc-1", "srv-1", maxCount = 5))

        // Stale older snapshot (version 4 < 5) with non-null 3 NEVER regresses newer synced 5.
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 4, barCount = 3))
        assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(5, tabCountStore.syncedVersion("acc-1", "srv-1"))

        // Optimistic write in flight (mobileBarCount != confirmedMobileBarCount) is ignored.
        reconcileLocalMobilePhoneTabCountFromSnapshot(
            tabCountStore,
            "acc-1",
            "srv-1",
            snap(version = 6, barCount = 2, confirmedBarCount = 5),
        )
        assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))
        assertEquals(5, tabCountStore.syncedVersion("acc-1", "srv-1"))

        // 3. Cold restart after Android synced count = 2 at version 6, followed by remote Reset at version 7:
        //    persisted syncedVersion = 6 detects the remote reset immediately after restart!
        reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", snap(version = 6, barCount = 2))
        val coldRestartStore = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 200L })
        assertEquals(2, coldRestartStore.storedCount("acc-1", "srv-1"))
        assertEquals(6, coldRestartStore.syncedVersion("acc-1", "srv-1"))
        reconcileLocalMobilePhoneTabCountFromSnapshot(coldRestartStore, "acc-1", "srv-1", snap(version = 7, barCount = null))
        assertNull(coldRestartStore.storedCount("acc-1", "srv-1"))
        assertEquals(7, coldRestartStore.syncedVersion("acc-1", "srv-1"))
        assertEquals(4, coldRestartStore.tabCount("acc-1", "srv-1", maxCount = 4))

        // 4. Pre-#17449 server (serverSupportsMobileBarCount = false) NEVER touches local store.
        coldRestartStore.setTabCount("acc-1", "srv-old", count = 2)
        reconcileLocalMobilePhoneTabCountFromSnapshot(
            coldRestartStore,
            "acc-1",
            "srv-old",
            snap(version = 10, barCount = null, supportsBarCount = false),
        )
        assertEquals(2, coldRestartStore.storedCount("acc-1", "srv-old"))
        assertNull(coldRestartStore.syncedVersion("acc-1", "srv-old"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pre17449ProdServerShrinkNeverSnapsBackAndUpgradePreservesLocalCount() =
        runTest {
            fun builtInJsonArray(keys: List<String>): String =
                keys.joinToString(prefix = "[", postfix = "]") { """{"kind":"built_in","key":"$it"}""" }

            fun prodV1450Snapshot(keys: List<String>, version: Int): RaftMobilePlacesSnapshot =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":$version,"mobilePlaces":${builtInJsonArray(keys)}}""",
                    ),
                )

            fun v1460Snapshot(keys: List<String>, version: Int, barCountJson: String): RaftMobilePlacesSnapshot =
                assertNotNull(
                    parseRaftMobilePlacesBody(
                        """{"mobilePlacesVersion":$version,"mobileBarCount":$barCountJson,"mobilePlaces":${builtInJsonArray(keys)}}""",
                    ),
                )

            val prefs = InMemoryRaftKeyValueStore()
            val tabCountStore = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 100L })
            val source = FakeMobilePlacesDataSource()
            val store =
                SharedMobileRailPlacesStore(
                    dataSource = source,
                    scope = backgroundScope,
                    isServerEnabled = { true },
                )
            store.setAccount("acc-1")
            store.setSurfaceActive(true)
            store.setActiveServer("srv-prod")

            // 1. Pre-#17449 prod v1.45.0 server omits "mobileBarCount" on GET, PATCH, and socket push.
            fun reconcile(): Int {
                val snap = store.state.value.activeSnapshot
                reconcileLocalMobilePhoneTabCountFromSnapshot(
                    tabCountStore = tabCountStore,
                    accountId = "acc-1",
                    serverId = "srv-prod",
                    snapshot = snap,
                )
                val serverBarCount = if (snap?.serverSupportsMobileBarCount == true) snap.mobileBarCount else null
                return resolveEffectiveMobilePhoneTabCount(
                    serverBarCount = serverBarCount,
                    localTabCount = tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4),
                    maxCount = 4,
                )
            }

            store.applySidebarOrderSnapshot("srv-prod", prodV1450Snapshot(RaftMobileBuiltInPlaceIds, version = 0))
            assertFalse(store.state.value.activeSnapshot!!.serverSupportsMobileBarCount)
            assertNull(store.state.value.activeSnapshot!!.confirmedMobileBarCount)
            assertEquals(4, reconcile())

            // Remove the 4th tab ("search") -> 4 -> 3 (flat orderedVisibleIds is unchanged!).
            tabCountStore.setTabCount("acc-1", "srv-prod", count = 3)
            val save3 = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += save3
            val job3 = async { store.saveOrder("srv-prod", RaftMobileBuiltInPlaceIds, MobilePlacesPatchField.Set(3)) }
            runCurrent()
            // Optimistic update on pre-#17449 server never pollutes snapshot.mobileBarCount or confirmedMobileBarCount.
            assertNull(store.state.value.activeSnapshot?.mobileBarCount)
            assertNull(store.state.value.activeSnapshot?.confirmedMobileBarCount)
            assertFalse(store.state.value.activeSnapshot!!.serverSupportsMobileBarCount)
            assertEquals(3, reconcile())
            // Prod v1.45.0 responds 200 OK without "mobileBarCount".
            save3.complete(MobilePlacesSaveWireResult.Saved(prodV1450Snapshot(RaftMobileBuiltInPlaceIds, version = 1)))
            assertEquals(RailPlacesSaveOutcome.Saved, job3.await())
            assertEquals(3, reconcile())
            assertEquals(3, tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4))

            // Remove a middle tab ("chat") -> 3 -> 2, and prod also pushes mobile_places:updated without mobileBarCount.
            val afterRemoveChat = listOf("activity", "tasks", "chat", "search", "artifacts", "members", "computers", "apps")
            tabCountStore.setTabCount("acc-1", "srv-prod", count = 2)
            val save2 = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += save2
            val job2 = async { store.saveOrder("srv-prod", afterRemoveChat, MobilePlacesPatchField.Set(2)) }
            runCurrent()
            assertEquals(2, reconcile())
            save2.complete(MobilePlacesSaveWireResult.Saved(prodV1450Snapshot(afterRemoveChat, version = 2)))
            assertEquals(RailPlacesSaveOutcome.Saved, job2.await())
            assertEquals(2, reconcile())
            val mapper = RealtimeEventMapper()
            val prodPush =
                assertIs<MobilePlacesUpdated>(
                    mapper.map(
                        RealtimeSocketEvents.MobilePlacesUpdated,
                        """{"serverId":"srv-prod","mobilePlacesVersion":2,"mobilePlaces":${builtInJsonArray(afterRemoveChat)}}""",
                    ),
                )
            store.applyRealtimeUpdated(prodPush)
            assertEquals(2, reconcile())
            assertEquals(2, tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4))

            // Shrink 2 -> 1 ("tasks" removed) and confirm it persists at 1 without snapping back.
            val afterRemoveTasks = listOf("activity", "tasks", "chat", "search", "artifacts", "members", "computers", "apps")
            tabCountStore.setTabCount("acc-1", "srv-prod", count = 1)
            val save1 = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += save1
            val job1 = async { store.saveOrder("srv-prod", afterRemoveTasks, MobilePlacesPatchField.Set(1)) }
            runCurrent()
            save1.complete(MobilePlacesSaveWireResult.Saved(prodV1450Snapshot(afterRemoveTasks, version = 3)))
            assertEquals(RailPlacesSaveOutcome.Saved, job1.await())
            assertEquals(1, reconcile())
            assertEquals(1, tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4))

            // 2. Upgrade transition: server upgrades from v1.45.0 to #17449+ / #17482 and returns explicit "mobileBarCount": null at version 3.
            //    Local pre-migration count (1) is preserved AND syncedVersion = 3 is recorded.
            store.applySidebarOrderSnapshot("srv-prod", v1460Snapshot(afterRemoveTasks, version = 3, barCountJson = "null"))
            assertTrue(store.state.value.activeSnapshot!!.serverSupportsMobileBarCount)
            assertNull(store.state.value.activeSnapshot!!.confirmedMobileBarCount)
            assertEquals(1, reconcile())
            assertEquals(1, tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4))
            assertEquals(3, tabCountStore.syncedVersion("acc-1", "srv-prod"))

            // 3. Server 409 conflict at strictly newer version 4 with explicit "mobileBarCount": null (remote reset)
            //    authoritatively resets local count to default 4 and advances syncedVersion to 4.
            val conflictNullResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += conflictNullResp
            val conflictNullJob = async { store.saveOrder("srv-prod", afterRemoveTasks, MobilePlacesPatchField.Set(2)) }
            runCurrent()
            assertEquals(2, store.state.value.activeSnapshot?.mobileBarCount)
            assertNull(store.state.value.activeSnapshot?.confirmedMobileBarCount)
            assertEquals(2, reconcile())
            assertEquals(1, tabCountStore.storedCount("acc-1", "srv-prod"))
            val parsedConflictNull =
                assertNotNull(
                    parseRaftMobilePlacesConflictBody(
                        """{"code":"MOBILE_PLACES_VERSION_CONFLICT","mobilePlacesVersion":4,"mobileBarCount":null,"mobilePlaces":${builtInJsonArray(afterRemoveTasks)}}""",
                    ),
                )
            conflictNullResp.complete(MobilePlacesSaveWireResult.Conflict(parsedConflictNull, traceId = "t-conflict-null"))
            assertEquals(RailPlacesSaveOutcome.Conflict, conflictNullJob.await())
            assertEquals(4, reconcile())
            assertNull(tabCountStore.storedCount("acc-1", "srv-prod"))
            assertEquals(4, tabCountStore.syncedVersion("acc-1", "srv-prod"))

            // 4. Server-confirmed write (3) followed by overlapping rapid saves (3 -> 2 -> 1) and failed rollback.
            val confirm3 = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += confirm3
            val confirm3Job = async { store.saveOrder("srv-prod", afterRemoveTasks, MobilePlacesPatchField.Set(3)) }
            runCurrent()
            confirm3.complete(MobilePlacesSaveWireResult.Saved(v1460Snapshot(afterRemoveTasks, version = 5, barCountJson = "3")))
            assertEquals(RailPlacesSaveOutcome.Saved, confirm3Job.await())
            assertEquals(3, reconcile())
            assertEquals(3, tabCountStore.storedCount("acc-1", "srv-prod"))
            assertEquals(5, tabCountStore.syncedVersion("acc-1", "srv-prod"))

            // Overlapping saves: 3 -> 2 (saveA) and 2 -> 1 (saveB) in flight simultaneously.
            val saveA = CompletableDeferred<MobilePlacesSaveWireResult>()
            val saveB = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += saveA
            source.saveQueue += saveB
            val jobA = async { store.saveOrder("srv-prod", afterRemoveTasks, MobilePlacesPatchField.Set(2)) }
            runCurrent()
            val jobB = async { store.saveOrder("srv-prod", afterRemoveTasks, MobilePlacesPatchField.Set(1)) }
            runCurrent()
            // saveA finishes first while saveB is still in flight: confirmed updates to 2, optimistic stays 1.
            saveA.complete(MobilePlacesSaveWireResult.Saved(v1460Snapshot(afterRemoveTasks, version = 6, barCountJson = "2")))
            assertEquals(RailPlacesSaveOutcome.Saved, jobA.await())
            assertEquals(1, store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(2, store.state.value.activeSnapshot?.confirmedMobileBarCount)
            assertEquals(1, reconcile())
            assertEquals(3, tabCountStore.storedCount("acc-1", "srv-prod"))
            // saveB fails (500): rolls back mobileBarCount to confirmed 2 and mirrors 2 to local cache at version 6.
            saveB.complete(MobilePlacesSaveWireResult.Failed(ScreenError("mobile_places_http_500", retryable = true, traceId = "t-500")))
            assertEquals(RailPlacesSaveOutcome.Failed, jobB.await())
            assertEquals(2, store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(2, store.state.value.activeSnapshot?.confirmedMobileBarCount)
            assertEquals(2, reconcile())
            assertEquals(2, tabCountStore.storedCount("acc-1", "srv-prod"))
            assertEquals(6, tabCountStore.syncedVersion("acc-1", "srv-prod"))

            // 5. True server-confirmed cross-device reset (version 7 > 6, explicit "mobileBarCount": null) resets local cache to 4.
            val resetPush =
                assertIs<MobilePlacesUpdated>(
                    mapper.map(
                        RealtimeSocketEvents.MobilePlacesUpdated,
                        """{"serverId":"srv-prod","mobilePlacesVersion":7,"mobileBarCount":null,"mobilePlaces":${builtInJsonArray(RaftMobileBuiltInPlaceIds)}}""",
                    ),
                )
            store.applyRealtimeUpdated(resetPush)
            assertEquals(4, reconcile())
            assertNull(tabCountStore.storedCount("acc-1", "srv-prod"))
            assertEquals(7, tabCountStore.syncedVersion("acc-1", "srv-prod"))
            assertEquals(4, tabCountStore.tabCount("acc-1", "srv-prod", maxCount = 4))
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fourCapDevicePreservesStoredFiveOnReadReorderAndAddAtCapAndWritesOnlyOnShrinkOrReset() =
        runTest {
            val prefs = InMemoryRaftKeyValueStore()
            val tabCountStore = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 100L })
            val source = FakeMobilePlacesDataSource()
            val store =
                SharedMobileRailPlacesStore(
                    dataSource = source,
                    scope = backgroundScope,
                    isServerEnabled = { true },
                )
            val places = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn)
            store.setAccount("acc-1")
            store.setSurfaceActive(true)
            store.setActiveServer("srv-1")

            // Android previously saved mobileBarCount = 5 at version 10.
            store.applySidebarOrderSnapshot(
                "srv-1",
                RaftMobilePlacesSnapshot(
                    mobilePlaces = places,
                    mobilePlacesVersion = 10,
                    mobileBarCount = 5,
                    serverSupportsMobileBarCount = true,
                ),
            )
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)

            // 1. Reading on a 4-cap device (iPhone) displays 4 places + Server (5th place first in More) and NEVER writes back.
            assertEquals(0, source.saveCalls.size)
            assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))
            assertEquals(10, tabCountStore.syncedVersion("acc-1", "srv-1"))
            val displayedCount =
                resolveEffectiveMobilePhoneTabCount(
                    serverBarCount = store.state.value.activeSnapshot?.mobileBarCount,
                    localTabCount = tabCountStore.tabCount("acc-1", "srv-1", maxCount = 4),
                    maxCount = 4,
                )
            assertEquals(4, displayedCount)
            val iosTabs =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = displayedCount,
                )
            assertEquals(listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey), iosTabs)
            val iosMore = appShellMobileServerMenuEntries(places, iosTabs, wide = false, guest = false, artifacts = true)
            assertEquals(RaftServerMenuEntry.Artifacts, iosMore.first())

            // On a 5-cap device, appShellDynamicPhoneTabKeys cleanly yields 5 places + Server (6 tabs).
            val fiveSlotTabs =
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = 5,
                )
            assertEquals(listOf("home", "activity", "tasks", AppShellSearchTabKey, "artifacts", AppShellServerTabKey), fiveSlotTabs)

            // 2. Reordering places on a 4-cap device sends mobileBarCount = Unchanged (server keeps 5!).
            val reorderedKeys = listOf("activity", "chat", "tasks", "search", "artifacts", "members", "computers", "apps")
            val reorderResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += reorderResp
            val reorderPatch =
                commitMobilePlacesEdit(
                    serverId = "srv-1",
                    accountId = "acc-1",
                    visibleOrder = reorderedKeys,
                    nextDisplayedTabBarCount = 4,
                    maxTabBarCount = 4,
                    store = store,
                    tabCountStore = tabCountStore,
                    scope = this,
                )
            assertEquals(MobilePlacesPatchField.Unchanged, reorderPatch)
            assertEquals(MobilePlacesPatchField.Unchanged, source.saveCalls.last().mobileBarCount)
            reorderResp.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = reorderedKeys.map(RaftRailPlace::builtIn),
                        mobilePlacesVersion = 11,
                        mobileBarCount = 5,
                        serverSupportsMobileBarCount = true,
                    ),
                ),
            )
            runCurrent()
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)
            assertEquals(5, store.state.value.activeSnapshot?.mobileBarCount)
            assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))
            assertEquals(11, tabCountStore.syncedVersion("acc-1", "srv-1"))

            // 3. Adding a place at full 4-slot cap (+ / drag More -> TabBar) displaces 4th place to More[0] and sends mobileBarCount = Unchanged!
            val addedAtCapKeys = listOf("activity", "chat", "tasks", "computers", "search", "artifacts", "members", "apps")
            val addAtCapResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += addAtCapResp
            val addAtCapPatch =
                commitMobilePlacesEdit(
                    serverId = "srv-1",
                    accountId = "acc-1",
                    visibleOrder = addedAtCapKeys,
                    nextDisplayedTabBarCount = 4,
                    maxTabBarCount = 4,
                    store = store,
                    tabCountStore = tabCountStore,
                    scope = this,
                )
            assertEquals(MobilePlacesPatchField.Unchanged, addAtCapPatch)
            assertEquals(MobilePlacesPatchField.Unchanged, source.saveCalls.last().mobileBarCount)
            addAtCapResp.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = addedAtCapKeys.map(RaftRailPlace::builtIn),
                        mobilePlacesVersion = 12,
                        mobileBarCount = 5,
                        serverSupportsMobileBarCount = true,
                    ),
                ),
            )
            runCurrent()
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)
            assertEquals(5, tabCountStore.storedCount("acc-1", "srv-1"))

            // 4. Explicit shrink below displayed cap (−, 4 -> 3) DOES send mobileBarCount = Set(3).
            val shrinkResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += shrinkResp
            val shrinkPatch =
                commitMobilePlacesEdit(
                    serverId = "srv-1",
                    accountId = "acc-1",
                    visibleOrder = addedAtCapKeys,
                    nextDisplayedTabBarCount = 3,
                    maxTabBarCount = 4,
                    store = store,
                    tabCountStore = tabCountStore,
                    scope = this,
                )
            assertEquals(MobilePlacesPatchField.Set(3), shrinkPatch)
            assertEquals(MobilePlacesPatchField.Set(3), source.saveCalls.last().mobileBarCount)
            assertEquals(3, store.state.value.activeSnapshot?.mobileBarCount)
            shrinkResp.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = addedAtCapKeys.map(RaftRailPlace::builtIn),
                        mobilePlacesVersion = 13,
                        mobileBarCount = 3,
                        serverSupportsMobileBarCount = true,
                    ),
                ),
            )
            runCurrent()
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)
            assertEquals(3, tabCountStore.storedCount("acc-1", "srv-1"))
            assertEquals(13, tabCountStore.syncedVersion("acc-1", "srv-1"))

            // 5. Direct unit checks for resolveMobileBarCountPatchForEdit edge cases:
            //    - Pre-migration local count (3) on #17449+ server with mobileBarCount = null migrates Set(3) on reorder
            //      so the server's version bump with null cannot falsely reset it back to 4.
            assertEquals(
                MobilePlacesPatchField.Set(3),
                resolveMobileBarCountPatchForEdit(
                    previousDisplayedCount = 3,
                    nextDisplayedCount = 3,
                    platformMaxCount = 4,
                    currentServerBarCount = null,
                    serverSupportsMobileBarCount = true,
                ),
            )
            //    - Default 4 on #17449+ server with mobileBarCount = null stays Unchanged on reorder.
            assertEquals(
                MobilePlacesPatchField.Unchanged,
                resolveMobileBarCountPatchForEdit(
                    previousDisplayedCount = 4,
                    nextDisplayedCount = 4,
                    platformMaxCount = 4,
                    currentServerBarCount = null,
                    serverSupportsMobileBarCount = true,
                ),
            )
            //    - Growing 4 -> 5 on a 5-cap device writes Set(5).
            assertEquals(
                MobilePlacesPatchField.Set(5),
                resolveMobileBarCountPatchForEdit(
                    previousDisplayedCount = 4,
                    nextDisplayedCount = 5,
                    platformMaxCount = 5,
                    currentServerBarCount = null,
                    serverSupportsMobileBarCount = true,
                ),
            )

            // 6. Failed shrink from null -> 3 (HTTP 500) on #17449+ server cleanly rolls back to default 4 without leaving dirty 3 in local store.
            val resetResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += resetResp
            val resetJob = async { store.reset("srv-1") }
            runCurrent()
            resetResp.complete(
                MobilePlacesSaveWireResult.Saved(
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = places,
                        mobilePlacesVersion = 14,
                        mobileBarCount = null,
                        serverSupportsMobileBarCount = true,
                    ),
                ),
            )
            assertEquals(RailPlacesSaveOutcome.Saved, resetJob.await())
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)
            assertNull(tabCountStore.storedCount("acc-1", "srv-1"))
            assertEquals(14, tabCountStore.syncedVersion("acc-1", "srv-1"))

            val failShrinkResp = CompletableDeferred<MobilePlacesSaveWireResult>()
            source.saveQueue += failShrinkResp
            commitMobilePlacesEdit(
                serverId = "srv-1",
                accountId = "acc-1",
                visibleOrder = RaftMobileBuiltInPlaceIds,
                nextDisplayedTabBarCount = 3,
                maxTabBarCount = 4,
                store = store,
                tabCountStore = tabCountStore,
                scope = this,
            )
            assertEquals(3, store.state.value.activeSnapshot?.mobileBarCount)
            failShrinkResp.complete(MobilePlacesSaveWireResult.Failed(ScreenError("mobile_places_http_500", retryable = true, traceId = "t-fail")))
            runCurrent()
            reconcileLocalMobilePhoneTabCountFromSnapshot(tabCountStore, "acc-1", "srv-1", store.state.value.activeSnapshot)
            assertNull(store.state.value.activeSnapshot?.mobileBarCount)
            assertNull(tabCountStore.storedCount("acc-1", "srv-1"))
            assertEquals(
                4,
                resolveEffectiveMobilePhoneTabCount(
                    serverBarCount = store.state.value.activeSnapshot?.mobileBarCount,
                    localTabCount = tabCountStore.tabCount("acc-1", "srv-1", maxCount = 4),
                    maxCount = 4,
                ),
            )
        }

    @Test
    fun tabBarAppsAlwaysEnabledOnMobileForNonBlankServerAndNeverEnablesOnDesktop() =
        runTest {
            assertTrue(appShellTabBarPlacesEnabled("srv-1", isDesktop = false))
            assertTrue(appShellTabBarAppsEnabled("srv-1", isDesktop = false))
            assertFalse(appShellTabBarPlacesEnabled("srv-1", isDesktop = true))
            assertFalse(appShellTabBarAppsEnabled("srv-1", isDesktop = true))
            assertFalse(appShellTabBarPlacesEnabled(null, isDesktop = false))
            assertFalse(appShellTabBarAppsEnabled(null, isDesktop = false))
            assertFalse(appShellTabBarPlacesEnabled("   ", isDesktop = false))
            assertFalse(appShellTabBarAppsEnabled("   ", isDesktop = false))
        }

    @Test
    fun tabBarAppsProjectionSurfacesAppsOnBarPopoverGridAndTabletRailWithoutBadges() {
        val stampApp = RaftRailPlaceApp(stampId, "Stamp", "/api/integration-logos/stamp.webp", "https://stamp.build")
        val vaultApp = RaftRailPlaceApp(vaultId, "Vault", null, "https://vault.example.test")
        val orderedWithApps =
            listOf(
                RaftRailPlace.app(stampApp),
                RaftRailPlace.builtIn("chat"),
                RaftRailPlace.builtIn("activity"),
                RaftRailPlace.builtIn("tasks"),
                RaftRailPlace.builtIn("search"),
                RaftRailPlace.builtIn("artifacts"),
                RaftRailPlace.builtIn("members"),
                RaftRailPlace.builtIn("computers"),
                RaftRailPlace.builtIn("apps"),
                RaftRailPlace.app(vaultApp),
            )

        // appsEnabled = false: Step 1 parity (Apps hidden everywhere).
        val step1Tabs =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = orderedWithApps,
                artifactsEnabled = true,
                isGuest = false,
                appsEnabled = false,
            )
        assertEquals(listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey), step1Tabs)
        val step1Popover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = orderedWithApps,
                phoneTabKeys = step1Tabs,
                wide = false,
                guest = false,
                artifacts = true,
                appsEnabled = false,
            )
        assertTrue(step1Popover.none { it is RaftMobilePopoverPlaceItem.App })

        // appsEnabled = true: Stamp sits in slot 0 on phone bottom bar; Vault sits at the end of popover grid.
        val step2Tabs =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = orderedWithApps,
                artifactsEnabled = true,
                isGuest = false,
                maxPlaceTabs = 4,
                appsEnabled = true,
            )
        assertEquals(listOf("app:$stampId", "home", "activity", "tasks", AppShellServerTabKey), step2Tabs)
        // Phase 2: an app:<clientId> in slot 0 is a true top-level destination and valid primary tab.
        assertEquals("app:$stampId", appShellPhonePrimaryTabKey(step2Tabs))

        val appMap = buildMobileAppPlacesByKey(orderedWithApps)
        val phonePayloads =
            appShellPhoneBottomTabs(
                selectedTab = "home",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
                activityUnreadCount = 5,
                orderedTabKeys = step2Tabs,
                appPlacesByKey = appMap,
                resolveAppIconUrl = { icon -> icon?.let { "https://api.raft.test$it" } },
            )
        val stampTab = phonePayloads.first()
        assertEquals("app:$stampId", stampTab.key)
        assertEquals("Stamp", stampTab.label)
        assertTrue(stampTab.isAppPlace)
        assertEquals("https://api.raft.test/api/integration-logos/stamp.webp", stampTab.avatarSource)
        assertEquals("Stamp", stampTab.avatarFallbackLabel)
        assertEquals(0, stampTab.badgeCount)
        assertFalse(stampTab.attentionDot)
        assertEquals(0, stampTab.nativeBadgeCount)

        val step2Popover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = orderedWithApps,
                phoneTabKeys = step2Tabs,
                wide = false,
                guest = false,
                artifacts = true,
                appsEnabled = true,
            )
        // With 5 built-in overflow places (search..apps), third-party Apps are NOT tiled past 4;
        // Vault remains reachable via the built-in Apps tile and Edit navigation bar.
        assertEquals(
            listOf("search", "artifacts", "members", "computers", "apps"),
            step2Popover.map { it.placeKey },
        )
        assertTrue(step2Popover.none { it is RaftMobilePopoverPlaceItem.App })

        // When fewer than 4 built-ins overflow (e.g. 5-tab bar without artifacts -> computers + apps),
        // Vault fills an open slot in that single row of 4.
        val fiveTabsNoArtifacts =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = orderedWithApps,
                artifactsEnabled = false,
                isGuest = false,
                maxPlaceTabs = 5,
                appsEnabled = true,
            )
        val popoverWithOpenSlot =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = orderedWithApps,
                phoneTabKeys = fiveTabsNoArtifacts,
                wide = false,
                guest = false,
                artifacts = false,
                appsEnabled = true,
            )
        assertEquals(
            listOf("members", "computers", "apps", "app:$vaultId"),
            popoverWithOpenSlot.map { it.placeKey },
        )
        assertEquals(vaultApp, assertIs<RaftMobilePopoverPlaceItem.App>(popoverWithOpenSlot.last()).app)

        // When Stamp is uninstalled on the server, trailing places shift up cleanly with zero gaps.
        val afterUninstall = orderedWithApps.filterNot { it.key == "app:$stampId" }
        val shiftedTabs =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = afterUninstall,
                artifactsEnabled = true,
                isGuest = false,
                maxPlaceTabs = 4,
                appsEnabled = true,
            )
        assertEquals(listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey), shiftedTabs)

        // Guests never see App places even when appsEnabled = true.
        val guestTabs =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = orderedWithApps,
                artifactsEnabled = false,
                isGuest = true,
                maxPlaceTabs = 4,
                appsEnabled = true,
            )
        assertEquals(listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey), guestTabs)
        assertEquals(
            emptyList(),
            appShellMobileServerPopoverPlaces(orderedWithApps, guestTabs, wide = false, guest = true, artifacts = false, appsEnabled = true),
        )

        // Native tablet rail projects installed App places with resolved icons and zero badges when appsEnabled = true.
        val builtInItems =
            listOf("home", "activity", "tasks", "artifacts", "members", "computers", "apps").map { key ->
                RaftBottomTabItemPayload(key = key, label = key, iconName = RaftLucideIconName.Circle, selected = key == "home")
            }
        val searchItem = RaftBottomTabItemPayload(key = AppShellRailSearchKey, label = "Search", iconName = RaftLucideIconName.Search)
        val tabletRail =
            projectNativeTabletRailItemsFromMobilePlaces(
                builtInItems = builtInItems,
                searchItem = searchItem,
                mobilePlaces = orderedWithApps,
                artifactsEnabled = true,
                isGuest = false,
                appsEnabled = true,
                resolveIconUrl = { icon -> icon?.let { "https://api.raft.test$it" } },
            )
        assertEquals("app:$stampId", tabletRail.first().key)
        assertTrue(tabletRail.first().isAppPlace)
        assertEquals("https://api.raft.test/api/integration-logos/stamp.webp", tabletRail.first().avatarSource)
        assertFalse(tabletRail.first().attentionDot)
        assertEquals("app:$vaultId", tabletRail.last().key)
        assertTrue(tabletRail.last().isAppPlace)
        assertNull(tabletRail.last().avatarSource)
    }

    @Test
    fun androidFivePlaceTabBarClientSwitchGatesStagingAndLocalAndNeverEnablesOnIos() {
        // Transition switch is ON: botiverse/slock#17482 shipped to production in server 1.46.0.
        assertTrue(APP_SHELL_ANDROID_FIVE_PLACE_TAB_BAR_PROD_ENABLED)
        assertEquals(5, AppShellPhoneAndroidMaxPlaceTabs)

        // Android + staging & local dev hosts auto-enable 5th place tab (6 total slots with Server).
        val stagingAndLocalUrls =
            listOf(
                "https://api-aws-staging.botiverse.dev/api/",
                "https://api-aws-staging.botiverse.dev",
                "https://raft-app-staging.botiverse.dev",
                "https://staging.raft.build",
                "https://staging.botiverse.dev:8443/api",
                "http://localhost:3000",
                "http://localhost",
                "http://api.localhost:3000/api/",
                "http://127.0.0.1:8080/api",
                "http://10.0.2.2:3000",
                "http://[::1]:3000/api",
            )
        stagingAndLocalUrls.forEach { url ->
            assertTrue(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = true, prodEnabled = false),
                "Expected Android 5-place bar enabled on staging/local URL: $url",
            )
            // iOS NEVER enables the 5th place tab even on staging/local or with prodEnabled = true.
            assertFalse(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = false, prodEnabled = false),
                "Expected iOS 5-place bar disabled on URL: $url",
            )
            assertFalse(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = false, prodEnabled = true),
                "Expected iOS 5-place bar disabled even when prodEnabled=true on URL: $url",
            )
        }

        // Android + production / custom prod / blank / malformed hosts stay capped at 4 while prodEnabled = false.
        val prodAndInvalidUrls =
            listOf(
                "https://app.raft.build",
                "https://api.raft.build/api/",
                "https://api.raft.build/staging",
                "https://staging@app.raft.build/api/",
                "https://chat.acme.example",
                null,
                "",
                "   ",
                "staging",
                "staging.raft.build",
            )
        prodAndInvalidUrls.forEach { url ->
            assertFalse(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = true, prodEnabled = false),
                "Expected Android 5-place bar disabled on prod/invalid URL while prodEnabled=false: $url",
            )
            // Flipping the client-side prod switch enables Android for prod hosts while keeping iOS at 4.
            assertTrue(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = true, prodEnabled = true),
                "Expected Android 5-place bar enabled when prodEnabled=true for: $url",
            )
            assertFalse(
                appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = url, isAndroid = false, prodEnabled = true),
                "Expected iOS 5-place bar always disabled for: $url",
            )
        }

        // Default (prod switch ON): Android enables on a production host, iOS stays capped.
        assertTrue(appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = "https://app.raft.build", isAndroid = true))
        assertFalse(appShellAndroidFivePlaceTabBarEnabled(serverBaseUrl = "https://app.raft.build", isAndroid = false))

        // Platform cap resolution.
        assertEquals(5, appShellPhoneMaxPlaceTabs(isAndroid = true, allowAndroidFivePlaces = true))
        assertEquals(4, appShellPhoneMaxPlaceTabs(isAndroid = true, allowAndroidFivePlaces = false))
        assertEquals(4, appShellPhoneMaxPlaceTabs(isAndroid = false, allowAndroidFivePlaces = true))
        assertEquals(4, appShellPhoneMaxPlaceTabs(isAndroid = false, allowAndroidFivePlaces = false))
    }

    @Test
    fun serverPopoverCapsThirdPartyAppsToRemainingSlotsInSingleRowOfFourWhileEditModeKeepsAllApps() {
        val twentyApps =
            (1..20).map { index ->
                val suffix = index.toString().padStart(12, '0')
                RaftRailPlaceApp(
                    clientId = "00000000-0000-4000-8000-$suffix",
                    name = "App $index",
                    iconUrl = null,
                    homepageUrl = "https://app$index.example.test",
                )
            }
        val placesWithTwentyApps =
            RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) + twentyApps.map(RaftRailPlace::app)

        // Default 4-tab bar + artifacts ON: 4 overflow built-ins fill the 1 row of 4 -> 0 Apps tiled.
        val defaultFourTabs =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = placesWithTwentyApps,
                artifactsEnabled = true,
                isGuest = false,
                maxPlaceTabs = 4,
                appsEnabled = true,
            )
        val defaultPopover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = placesWithTwentyApps,
                phoneTabKeys = defaultFourTabs,
                wide = false,
                guest = false,
                artifacts = true,
                appsEnabled = true,
            )
        assertEquals(listOf("artifacts", "members", "computers", "apps"), defaultPopover.map { it.placeKey })

        // Default 4-tab bar + artifacts OFF: 3 built-ins overflow -> at most 1 App fills the 4th slot.
        val noArtifactsPopover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = placesWithTwentyApps,
                phoneTabKeys = defaultFourTabs,
                wide = false,
                guest = false,
                artifacts = false,
                appsEnabled = true,
            )
        assertEquals(
            listOf("members", "computers", "apps", "app:${twentyApps[0].clientId}"),
            noArtifactsPopover.map { it.placeKey },
        )

        // Android 5-tab bar + artifacts OFF: 2 built-ins overflow -> at most 2 Apps fill remaining slots (4 total).
        val fiveTabsNoArtifacts =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = placesWithTwentyApps,
                artifactsEnabled = false,
                isGuest = false,
                maxPlaceTabs = 5,
                appsEnabled = true,
            )
        val fiveTabsPopover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = placesWithTwentyApps,
                phoneTabKeys = fiveTabsNoArtifacts,
                wide = false,
                guest = false,
                artifacts = false,
                appsEnabled = true,
            )
        assertEquals(
            listOf("computers", "apps", "app:${twentyApps[0].clientId}", "app:${twentyApps[1].clientId}"),
            fiveTabsPopover.map { it.placeKey },
        )

        // Interleaved custom order preserves user placement while still capping Apps to remaining slots.
        val customInterleaved =
            listOf(
                RaftRailPlace.builtIn("chat"),
                RaftRailPlace.builtIn("activity"),
                RaftRailPlace.builtIn("tasks"),
                RaftRailPlace.builtIn("search"),
                RaftRailPlace.builtIn("members"),
                RaftRailPlace.app(twentyApps[3]),
                RaftRailPlace.builtIn("computers"),
                RaftRailPlace.app(twentyApps[7]),
                RaftRailPlace.builtIn("apps"),
                RaftRailPlace.app(twentyApps[9]),
            )
        val customPopover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = customInterleaved,
                phoneTabKeys = fiveTabsNoArtifacts,
                wide = false,
                guest = false,
                artifacts = false,
                appsEnabled = true,
            )
        assertEquals(
            listOf("app:${twentyApps[3].clientId}", "computers", "app:${twentyApps[7].clientId}", "apps"),
            customPopover.map { it.placeKey },
        )

        // Shrunk 1-tab bar keeps all 7 overflow built-ins reachable while tiling 0 Apps.
        val oneTab =
            appShellDynamicPhoneTabKeys(
                enabled = true,
                mobilePlaces = placesWithTwentyApps,
                artifactsEnabled = true,
                isGuest = false,
                maxPlaceTabs = 1,
                appsEnabled = true,
            )
        val oneTabPopover =
            appShellMobileServerPopoverPlaces(
                mobilePlaces = placesWithTwentyApps,
                phoneTabKeys = oneTab,
                wide = false,
                guest = false,
                artifacts = true,
                appsEnabled = true,
            )
        assertEquals(
            listOf("activity", "tasks", "search", "artifacts", "members", "computers", "apps"),
            oneTabPopover.map { it.placeKey },
        )

        // Edit navigation bar still exposes all 20 installed Apps in More so users can add any App to the bar.
        val editState =
            MobilePlacesEditState.fromMobilePlaces(
                mobilePlaces = placesWithTwentyApps,
                artifactsEnabled = true,
                isGuest = false,
                maxTabBarCount = 4,
                tabBarCount = 4,
                appsEnabled = true,
            )
        assertEquals(24, editState.moreIds.size)
        twentyApps.forEach { app ->
            assertTrue("app:${app.clientId}" in editState.moreIds, "Expected ${app.name} in Edit More grid")
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reloadIfStaleAsyncSkipsBurstFreshnessReloadsWithinWindowAndReloadsOnceStale() =
        runTest {
            var now = 1_000L
            val source = FakeMobilePlacesDataSource()
            val snapshot =
                RaftMobilePlacesSnapshot(
                    mobilePlaces = RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn),
                    mobilePlacesVersion = 3,
                )
            source.nextReadResult = DataResult.Content(snapshot)
            val store =
                SharedMobileRailPlacesStore(
                    dataSource = source,
                    scope = backgroundScope,
                    isServerEnabled = { true },
                    nowMs = { now },
                )

            // Seeded from Home's sidebar-order snapshot -> freshness burst reloads skip within 5 s.
            store.applySidebarOrderSnapshot("srv-1", snapshot)
            assertFalse(store.reloadIfStaleAsync("srv-1"))
            now += RaftSidebarOrderBurstCoalesceMs - 1L
            assertFalse(store.reloadIfStaleAsync("srv-1"))
            runCurrent()
            assertEquals(0, source.readCalls.size)

            // Once stale (>= 5 s), first freshness reload runs and subsequent burst within 5 s skips.
            now += 1L
            assertTrue(store.reloadIfStaleAsync("srv-1"))
            runCurrent()
            assertEquals(1, source.readCalls.size)
            assertFalse(store.reloadIfStaleAsync("srv-1"))
            runCurrent()
            assertEquals(1, source.readCalls.size)
        }

    private data class RecordedMobilePlacesSave(
        val serverId: String,
        val mobilePlaces: MobilePlacesPatchField<List<String>?>,
        val mobileBarCount: MobilePlacesPatchField<Int?>,
        val mobilePlacesVersion: Int,
    )

    private class FakeMobilePlacesDataSource : MobilePlacesDataSource {
        val readCalls = mutableListOf<String>()
        val saveCalls = mutableListOf<RecordedMobilePlacesSave>()
        var nextReadResult: DataResult<RaftMobilePlacesSnapshot?> = DataResult.Content(null)
        val saveQueue = ArrayDeque<CompletableDeferred<MobilePlacesSaveWireResult>>()

        override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> {
            readCalls += serverId
            return nextReadResult
        }

        override suspend fun saveServerMobilePlaces(
            serverId: String,
            mobilePlaces: MobilePlacesPatchField<List<String>?>,
            mobileBarCount: MobilePlacesPatchField<Int?>,
            mobilePlacesVersion: Int,
        ): MobilePlacesSaveWireResult {
            saveCalls += RecordedMobilePlacesSave(serverId, mobilePlaces, mobileBarCount, mobilePlacesVersion)
            return saveQueue.removeFirst().await()
        }
    }
}
