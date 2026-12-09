package build.raft.app.data

import build.raft.app.RaftLucideIconName
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.projectRailItemsFromServerPlaces
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `RailPlaceApp.monochromeIconUrl` (slock#18727, #proj-apps:#152): additive and nullable on the
 * desktop places, mobile places and placeableApps payloads; older payloads lack it.
 */
class RaftRailPlaceAppMonochromeIconTest {
    private val stampId = "11111111-2222-4333-8444-555555555555"
    private val vaultId = "11111111-2222-4333-8444-666666666666"

    private fun appEntry(clientId: String, name: String, monochrome: String?): String {
        val field =
            when (monochrome) {
                null -> ""
                "<null>" -> "\"monochromeIconUrl\": null,"
                "<number>" -> "\"monochromeIconUrl\": 7,"
                else -> "\"monochromeIconUrl\": \"$monochrome\","
            }
        return """
            {
              "kind": "app",
              "key": "app:$clientId",
              "app": {
                "clientId": "$clientId",
                "name": "$name",
                "iconUrl": "/api/integration-logos/$name.webp",
                $field
                "homepageUrl": "https://$name.example.test"
              }
            }
        """.trimIndent()
    }

    private fun placesArray(vararg entries: String) = Json.parseToJsonElement("[${entries.joinToString(",")}]")

    @Test
    fun desktopPlacesParseMonochromeIconWhenPresentAndNullOtherwise() {
        val places =
            parseRaftRailPlacesArray(
                placesArray(
                    appEntry(stampId, "stamp", "/api/integration-icons/stamp-mono.webp"),
                    appEntry(vaultId, "vault", null),
                ),
            )
        assertEquals("/api/integration-icons/stamp-mono.webp", places[0].app?.monochromeIconUrl)
        assertEquals("/api/integration-logos/stamp.webp", places[0].app?.iconUrl)
        // An older server omits the field: the place still parses, with no monochrome icon.
        assertEquals("vault", places[1].app?.name)
        assertNull(places[1].app?.monochromeIconUrl)
    }

    @Test
    fun mobilePlacesParseMonochromeIconWhenPresentAndNullOtherwise() {
        val places =
            parseRaftMobilePlacesArray(
                placesArray(
                    appEntry(stampId, "stamp", "https://cdn.raft.test/stamp-mono.webp"),
                    appEntry(vaultId, "vault", null),
                ),
            )
        assertEquals("https://cdn.raft.test/stamp-mono.webp", places[0].app?.monochromeIconUrl)
        assertNull(places[1].app?.monochromeIconUrl)
    }

    @Test
    fun explicitNullBlankOrNonStringMonochromeIconParsesAsNullWithoutDroppingTheApp() {
        for (value in listOf("<null>", "", "   ", "<number>")) {
            val desktop = parseRaftRailPlacesArray(placesArray(appEntry(stampId, "stamp", value)))
            val mobile = parseRaftMobilePlacesArray(placesArray(appEntry(stampId, "stamp", value)))
            assertEquals(1, desktop.size, "desktop value=$value")
            assertEquals(1, mobile.size, "mobile value=$value")
            assertNull(desktop.single().app?.monochromeIconUrl, "desktop value=$value")
            assertNull(mobile.single().app?.monochromeIconUrl, "mobile value=$value")
        }
    }

    @Test
    fun placeableAppsParseMonochromeIcon() {
        val apps =
            parseRaftRailPlaceAppsArray(
                Json.parseToJsonElement(
                    """
                    [
                      { "clientId": "$stampId", "name": "Stamp", "homepageUrl": "https://stamp.build",
                        "iconUrl": null, "monochromeIconUrl": "/api/integration-icons/stamp-mono.webp" },
                      { "clientId": "$vaultId", "name": "Vault", "homepageUrl": "https://vault.example.test" }
                    ]
                    """.trimIndent(),
                ),
            )
        assertEquals(listOf("/api/integration-icons/stamp-mono.webp", null), apps.map { it.monochromeIconUrl })
    }

    @Test
    fun railAndPhoneBarPayloadsCarryTheResolvedMonochromeIcon() {
        val withMono =
            RaftRailPlaceApp(
                clientId = stampId,
                name = "Stamp",
                iconUrl = "/logo.webp",
                homepageUrl = "https://stamp.build",
                monochromeIconUrl = "/mono.webp",
            )
        val withoutMono = withMono.copy(clientId = vaultId, name = "Vault", monochromeIconUrl = null)
        val resolve: (String?) -> String? = { raw -> raw?.let { "https://api.raft.test$it" } }

        val rail =
            projectRailItemsFromServerPlaces(
                builtInItems = emptyList<RaftBottomTabItemPayload>(),
                snapshot =
                    RaftRailPlacesSnapshot(
                        places = listOf(RaftRailPlace.app(withMono), RaftRailPlace.app(withoutMono)),
                        placesVersion = 1,
                    ),
                resolveIconUrl = resolve,
            ).filter { it.isAppPlace }
        assertEquals(
            listOf("https://api.raft.test/mono.webp", null),
            rail.map { it.monochromeIconSource },
        )
        assertEquals(
            listOf("https://api.raft.test/logo.webp", "https://api.raft.test/logo.webp"),
            rail.map { it.avatarSource },
        )

        val phone =
            appShellPhoneBottomTabs(
                selectedTab = "home",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
                orderedTabKeys = listOf("app:$stampId", "app:$vaultId", "home"),
                appPlacesByKey = mapOf("app:$stampId" to withMono, "app:$vaultId" to withoutMono),
                resolveAppIconUrl = resolve,
            )
        val stampTab = assertNotNull(phone.firstOrNull { it.key == "app:$stampId" })
        val vaultTab = assertNotNull(phone.firstOrNull { it.key == "app:$vaultId" })
        assertEquals("https://api.raft.test/mono.webp", stampTab.monochromeIconSource)
        assertEquals(RaftLucideIconName.Blocks, stampTab.iconName)
        assertNull(vaultTab.monochromeIconSource)
    }
}
