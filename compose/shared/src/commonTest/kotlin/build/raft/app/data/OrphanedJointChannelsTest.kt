package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings › Server's Orphaned joint channels (`GET /api/channels/joint-connections` and
 * `POST /api/channels/:id/disconnect`, web `OrphanedJointChannelsSection.tsx`).
 */
class OrphanedJointChannelsTest {
    private data class RecordedRequest(
        val method: String,
        val path: String,
        val serverIdOverride: ServerId?,
    )

    private class ScriptedJointNetworkClient : RaftNetworkClient {
        private val scripted = mutableMapOf<Pair<String, String>, ArrayDeque<HomeNetworkResponse>>()
        val requests = mutableListOf<RecordedRequest>()

        fun respond(method: String, path: String, code: Int, bodyText: String) {
            scripted.getOrPut(method to path) { ArrayDeque() }.addLast(
                if (code in 200..299) {
                    HomeNetworkResponse(code = code, bodyText = bodyText)
                } else {
                    HomeNetworkResponse(code = code, bodyText = null, errorBodyText = bodyText)
                }
            )
        }

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requests += RecordedRequest(method = method, path = path, serverIdOverride = serverIdOverride)
            return scripted[method to path]?.removeFirstOrNull()
                ?: error("Unexpected request $method $path")
        }
    }

    private val sampleConnectionsJson =
        """{"connections":[
            {"channelId":"ch-zeta","name":"zeta-sync","role":"participant","memberCount":0,"isMember":false,"archived":false,"servers":[{"serverId":"srv-host","name":"Acme","role":"host"},{"serverId":"srv-1","name":"Current","role":"participant"}]},
            {"channelId":"ch-alpha","name":"Alpha-Sync","role":"participant","memberCount":0,"isMember":false,"archived":false,"servers":[{"serverId":"srv-host","name":"Beta","role":"host"},{"serverId":"srv-2","name":"Gamma","role":"participant"},{"serverId":"srv-1","name":"Current","role":"participant"}]},
            {"channelId":"ch-host","name":"host-empty","role":"host","memberCount":0,"isMember":false,"archived":false,"servers":[{"serverId":"srv-1","name":"Current","role":"host"}]},
            {"channelId":"ch-active","name":"active-joint","role":"participant","memberCount":3,"isMember":true,"archived":false,"servers":[{"serverId":"srv-host","name":"Acme","role":"host"},{"serverId":"srv-1","name":"Current","role":"participant"}]}
        ]}"""

    @Test
    fun parsesFiltersAndSortsOrphanedParticipantJointChannels() {
        val parsed = parseSharedServerJointConnections(sampleConnectionsJson)!!
        assertEquals(4, parsed.size)
        val orphaned = filterAndSortOrphanedJointConnections(parsed)
        assertEquals(listOf("ch-alpha", "ch-zeta"), orphaned.map { it.channelId })
        assertEquals(listOf("Alpha-Sync", "zeta-sync"), orphaned.map { it.name })
        assertEquals(JointChannelRole.Participant, orphaned[0].role)
        assertEquals(3, orphaned[0].servers.size)
        assertNull(parseSharedServerJointConnections("""{"wrong":[]}"""))
    }

    @Test
    fun onlyOwnersAndAdminsCanFederateChannels() {
        assertTrue(serverRoleCanFederateChannels("owner"))
        assertTrue(serverRoleCanFederateChannels("admin"))
        assertTrue(serverRoleCanFederateChannels(" Admin "))
        assertFalse(serverRoleCanFederateChannels("member"))
        assertFalse(serverRoleCanFederateChannels("guest"))
        assertFalse(serverRoleCanFederateChannels(null))
    }

    @Test
    fun memberSkipsFetchAndAdminDisconnectsOrphanedChannelWithToast() = runTest {
        val network =
            ScriptedJointNetworkClient().apply {
                respond("GET", "channels/joint-connections", 200, sampleConnectionsJson)
                respond("POST", "channels/ch-alpha/disconnect", 200, """{"ok":true}""")
            }
        val store = SharedOrphanedJointChannelsStore(NetworkOrphanedJointChannelsDataSource(network), this)

        store.dispatch(SharedOrphanedJointChannelsIntent.Load("srv-1", canFederate = false))
        runCurrent()
        assertEquals(emptyList(), store.state.value.orphaned)
        assertEquals(0, network.requests.size)

        store.dispatch(SharedOrphanedJointChannelsIntent.Load("srv-1", canFederate = true))
        runCurrent()
        assertEquals(listOf("ch-alpha", "ch-zeta"), store.state.value.orphaned.map { it.channelId })
        assertEquals(ServerId("srv-1"), network.requests.last().serverIdOverride)

        store.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-alpha"))
        assertEquals("ch-alpha", store.state.value.confirmingChannelId)
        store.dispatch(SharedOrphanedJointChannelsIntent.DismissConfirm)
        assertNull(store.state.value.confirmingChannelId)

        store.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-alpha"))
        store.dispatch(SharedOrphanedJointChannelsIntent.ConfirmDisconnect)
        runCurrent()

        assertEquals(listOf("ch-zeta"), store.state.value.orphaned.map { it.channelId })
        assertNull(store.state.value.confirmingChannelId)
        assertNull(store.state.value.disconnectingChannelId)
        assertNull(store.state.value.disconnectError)
        assertFalse(store.state.value.disconnectFailedGeneric)
        val toast = store.state.value.disconnectedToast!!
        assertEquals("Alpha-Sync", toast.channelName)
        assertEquals(ServerId("srv-1"), network.requests.last().serverIdOverride)

        store.dispatch(SharedOrphanedJointChannelsIntent.ConsumeToast(toast.id))
        assertNull(store.state.value.disconnectedToast)
    }

    @Test
    fun fourXxShowsServerRefusalAndFiveXxOrCodeOnlyFallsBackToGenericCopy() = runTest {
        val network =
            ScriptedJointNetworkClient().apply {
                respond("GET", "channels/joint-connections", 200, sampleConnectionsJson)
                respond("POST", "channels/ch-alpha/disconnect", 409, """{"code":"guests_present","error":"Remove guests before disconnecting."}""")
                respond("POST", "channels/ch-alpha/disconnect", 409, """{"code":"guests_present","error":"guests_present"}""")
                respond("POST", "channels/ch-alpha/disconnect", 500, """{"error":"internal db exploded"}""")
            }
        val store = SharedOrphanedJointChannelsStore(NetworkOrphanedJointChannelsDataSource(network), this)
        store.dispatch(SharedOrphanedJointChannelsIntent.Load("srv-1", canFederate = true))
        runCurrent()

        // 4xx human refusal: dialog closes and surfaces server sentence
        store.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-alpha"))
        store.dispatch(SharedOrphanedJointChannelsIntent.ConfirmDisconnect)
        runCurrent()
        assertNull(store.state.value.confirmingChannelId)
        assertNull(store.state.value.disconnectingChannelId)
        assertEquals("Remove guests before disconnecting.", store.state.value.disconnectError)
        assertFalse(store.state.value.disconnectFailedGeneric)
        assertEquals(2, store.state.value.orphaned.size)

        // 4xx code-only error string: falls back to localized generic copy
        store.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-alpha"))
        store.dispatch(SharedOrphanedJointChannelsIntent.ConfirmDisconnect)
        runCurrent()
        assertNull(store.state.value.disconnectError)
        assertTrue(store.state.value.disconnectFailedGeneric)

        // 5xx failure: dialog closes and NEVER leaks raw 5xx text
        store.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-alpha"))
        store.dispatch(SharedOrphanedJointChannelsIntent.ConfirmDisconnect)
        runCurrent()
        assertNull(store.state.value.confirmingChannelId)
        assertNull(store.state.value.disconnectError)
        assertTrue(store.state.value.disconnectFailedGeneric)
    }

    @Test
    fun switchingServerResetsStateAndFailedLoadStaysHidden() = runTest {
        val network =
            ScriptedJointNetworkClient().apply {
                respond("GET", "channels/joint-connections", 200, sampleConnectionsJson)
                respond("GET", "channels/joint-connections", 500, """{"error":"boom"}""")
            }
        val store = SharedOrphanedJointChannelsStore(NetworkOrphanedJointChannelsDataSource(network), this)
        store.dispatch(SharedOrphanedJointChannelsIntent.Load("srv-1", canFederate = true))
        runCurrent()
        assertEquals(2, store.state.value.orphaned.size)

        store.dispatch(SharedOrphanedJointChannelsIntent.Load("srv-2", canFederate = true))
        runCurrent()
        assertEquals("srv-2", store.state.value.serverId)
        assertEquals(emptyList(), store.state.value.orphaned)
    }
}
