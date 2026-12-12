package build.raft.app.shell

import build.raft.app.data.DataResult
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.MobilePlacesDataSource
import build.raft.app.data.MobilePlacesPatchField
import build.raft.app.data.MobilePlacesSaveWireResult
import build.raft.app.data.RaftMobilePlacesSnapshot
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlacesSnapshot
import build.raft.app.data.ServerRailPlacesEntry
import build.raft.app.data.ScreenError
import build.raft.app.data.SettingsServerSidebarOrderSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedMobileRailPlacesStore
import build.raft.app.data.SharedRailPlacesState
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * dm:@artin:#223: after customising the phone tab bar on server A, switching to server B kept
 * showing A's bar. The places are per server on the wire (`GET /servers/:id/sidebar-order`
 * `mobilePlaces`, like web's rail), so B must show B's own bar and A's must never be filed under B.
 */
class AppShellMobilePlacesServerSwitchTest {
    private val serverA = "srv-a"
    private val serverB = "srv-b"

    // A's custom bar: Tasks, Artifacts, Members, Computers first, written several times (version 3).
    private val customA =
        RaftMobilePlacesSnapshot(
            mobilePlaces =
                listOf("tasks", "artifacts", "members", "computers", "chat", "activity", "search", "apps")
                    .map(RaftRailPlace::builtIn),
            mobilePlacesVersion = 3,
        )

    // B was never customised: the server's default order at version 0.
    private val defaultB =
        RaftMobilePlacesSnapshot(
            mobilePlaces =
                listOf("chat", "activity", "tasks", "search", "artifacts", "members", "computers", "apps")
                    .map(RaftRailPlace::builtIn),
            mobilePlacesVersion = 0,
        )

    @Test
    fun homeSidebarOrderIsOnlyTakenFromTheReadyServersOwnSnapshot() {
        val homeOnA = homeContent(serverA, customA)

        assertSame(customA, appShellHomeSidebarOrderFor(homeOnA, serverA)?.mobilePlaces)
        // Switched to B while Home still holds A's content: nothing to seed B with.
        assertNull(appShellHomeSidebarOrderFor(homeOnA, serverB))
        assertNull(appShellHomeSidebarOrderFor(homeOnA, null))
        assertNull(appShellHomeSidebarOrderFor(homeOnA, " "))
        assertNull(appShellHomeSidebarOrderFor(SharedHomeContentState.Loading(), serverA))
    }

    @Test
    fun switchingServersShowsTheNewServersBarNotTheCustomOneFromTheLastServer() =
        runTest {
            val source = ReadsByServer(mapOf(serverA to customA, serverB to defaultB))
            val store = SharedMobileRailPlacesStore(dataSource = source, scope = backgroundScope)
            store.setAccount("user-1")
            store.setSurfaceActive(true)

            // On A: the bar is A's custom one.
            store.setActiveServer(serverA)
            val homeOnA = homeContent(serverA, customA)
            appShellHomeSidebarOrderFor(homeOnA, serverA)?.let { store.applySidebarOrderSnapshot(serverA, it.mobilePlaces) }
            assertEquals(
                listOf("tasks", "artifacts", "members", "computers", AppShellServerTabKey),
                barKeys(appShellMobilePlacesSnapshotFor(store.state.value, serverA)),
            )

            // Switch to B: the shell's ready server is B in the same frame, but the store's active
            // server is still A until its LaunchedEffect runs, and Home still holds A's content.
            val readyServerId = serverB
            assertEquals(serverA, store.state.value.activeServerId)
            assertSame(customA, store.state.value.activeSnapshot)
            assertNull(appShellMobilePlacesSnapshotFor(store.state.value, readyServerId))
            assertEquals(defaultBarKeys, barKeys(appShellMobilePlacesSnapshotFor(store.state.value, readyServerId)))

            // The seeding effect re-runs for B with Home's (still A's) sidebar order: it is skipped.
            appShellHomeSidebarOrderFor(homeOnA, readyServerId)?.let {
                store.applySidebarOrderSnapshot(readyServerId, it.mobilePlaces)
            }
            assertNull(store.state.value.byServer[serverB])

            // B's own read lands and B shows its own (default) bar; A keeps its custom one.
            store.setActiveServer(readyServerId)
            store.reload(serverB)
            assertSame(defaultB, appShellMobilePlacesSnapshotFor(store.state.value, serverB))
            assertEquals(defaultBarKeys, barKeys(appShellMobilePlacesSnapshotFor(store.state.value, serverB)))
            assertSame(customA, appShellMobilePlacesSnapshotFor(store.state.value, serverA))
        }

    @Test
    fun seedingBWithAsPlacesWouldStickBecauseBsOwnLowerVersionIsRejected() =
        runTest {
            // Why the gate matters: once A's version-3 list sits under B, B's version-0 read is
            // treated as stale and dropped, so B keeps A's bar for the rest of the session.
            val source = ReadsByServer(mapOf(serverB to defaultB))
            val store = SharedMobileRailPlacesStore(dataSource = source, scope = backgroundScope)
            store.setAccount("user-1")
            store.setActiveServer(serverB)
            store.applySidebarOrderSnapshot(serverB, customA)
            store.reload(serverB)
            assertSame(customA, store.state.value.byServer[serverB]?.snapshot)
        }

    @Test
    fun desktopRailIsReadForTheReadyServerNotTheStoresLaggingActiveServer() {
        val railA = RaftRailPlacesSnapshot(places = listOf("chat", "activity", "tasks").map(RaftRailPlace::builtIn), placesVersion = 4)
        val railB = RaftRailPlacesSnapshot(places = listOf("chat", "activity").map(RaftRailPlace::builtIn), placesVersion = 0)
        // Right after switching to B the store still names A as active.
        val state =
            SharedRailPlacesState(
                activeServerId = serverA,
                byServer = mapOf(serverA to ServerRailPlacesEntry(railA, loadedAtMs = 1L)),
            )
        assertSame(railA, state.activeSnapshot)
        assertNull(appShellRailPlacesSnapshotFor(state, serverB))
        assertSame(railA, appShellRailPlacesSnapshotFor(state, serverA))
        assertNull(appShellRailPlacesSnapshotFor(state, " "))

        val loaded = state.copy(byServer = state.byServer + (serverB to ServerRailPlacesEntry(railB, loadedAtMs = 2L)))
        assertSame(railB, appShellRailPlacesSnapshotFor(loaded, serverB))
    }

    private fun barKeys(snapshot: RaftMobilePlacesSnapshot?): List<String> =
        appShellDynamicPhoneTabKeys(
            enabled = true,
            mobilePlaces = snapshot?.mobilePlaces,
            artifactsEnabled = true,
            isGuest = false,
            maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
        )

    private val defaultBarKeys =
        listOf("home", "activity", "tasks", AppShellSearchTabKey, AppShellServerTabKey)

    private fun homeContent(serverId: String, mobilePlaces: RaftMobilePlacesSnapshot): SharedHomeContentState {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "user-1", email = "user@slock.ai", displayName = "Artin"),
                accessToken = "access-token",
                refreshToken = "refresh-token",
                selectedServerId = serverId,
                selectedServerSlug = serverId,
                servers = listOf(StoredAuthServer(id = serverId, name = serverId, slug = serverId)),
            )
        return SharedHomeContentState.Content(
            snapshot =
                HomeSnapshot(
                    server = ServerSummary(ServerId(serverId), serverId),
                    currentMember =
                        MemberProfile(
                            id = MemberId("user-1"),
                            displayName = "Artin",
                            handle = "user@slock.ai",
                            kind = MemberKind.Human,
                        ),
                    channels = emptyList(),
                    directMessages = emptyList(),
                    unreadTotal = 0,
                    sidebarOrder = SettingsServerSidebarOrderSnapshot(mobilePlaces = mobilePlaces),
                ),
            session = session,
        )
    }

    private class ReadsByServer(private val byServer: Map<String, RaftMobilePlacesSnapshot>) : MobilePlacesDataSource {
        override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> =
            DataResult.Content(byServer[serverId])

        override suspend fun saveServerMobilePlaces(
            serverId: String,
            mobilePlaces: MobilePlacesPatchField<List<String>?>,
            mobileBarCount: MobilePlacesPatchField<Int?>,
            mobilePlacesVersion: Int,
        ): MobilePlacesSaveWireResult = MobilePlacesSaveWireResult.Failed(ScreenError(code = "unused", retryable = false, traceId = null))
    }
}
