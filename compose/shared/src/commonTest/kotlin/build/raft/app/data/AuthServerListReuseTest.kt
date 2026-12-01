package build.raft.app.data

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #proj-mobile:#503 (artin, 1.33.0, 12-01 21:50): after `auth/me` confirmed the session, the server
 * list went out three times in three seconds: the restore's `servers` + `servers/order`, then the
 * server panel's reload twice (each cancelled when the panel closed). A list fetched seconds ago now
 * answers the restore that follows and the panel.
 */
class AuthServerListReuseTest {
    @Test
    fun aSecondRestoreAndThePanelReuseTheListTheFirstRestoreFetched() = runBlocking {
        var now = 1_000L
        val api = AuthDataSourceTest.FakeAuthApi()
        val logs = mutableListOf<String>()
        val source =
            SharedAuthDataSource(transport = api, sessionStore = InMemoryRaftAuthSessionStore(session()), diagnosticsLogger = { logs += it })
                .apply { nowMillis = { now } }

        assertTrue(source.restoreSession() is SharedAuthResult.Success)
        now += 70L
        // The metadata the restore wrote re-runs it (BindingMetadataChanged → RefreshSilently).
        assertTrue(source.restoreSession() is SharedAuthResult.Success)
        now += 2_300L
        // The server panel opens twice in the next seconds.
        repeat(2) {
            assertTrue(source.loadServers(reuseFetchedWithinMillis = RAFT_SERVER_LIST_REUSE_MILLIS) is SharedAuthResult.Success)
        }

        assertEquals(1, api.serversAuthorizations.size, "before: 3 × servers")
        assertEquals(1, api.serverOrderAuthorizations.size, "before: 2 × servers/order (+1 cancelled)")
        assertTrue(logs.any { it.startsWith("auth_restore_server_list result=reused") })
        assertEquals(2, logs.count { it.startsWith("auth_servers_load_result result=reused") })
    }

    @Test
    fun flowsThatChangedTheListAndAnOldListStillAsk() = runBlocking {
        var now = 1_000L
        val api = AuthDataSourceTest.FakeAuthApi()
        val source =
            SharedAuthDataSource(transport = api, sessionStore = InMemoryRaftAuthSessionStore(session()))
                .apply { nowMillis = { now } }

        source.restoreSession()
        // A join / create / invite reloads without reuse: always fresh.
        source.loadServers()
        assertEquals(2, api.serversAuthorizations.size)

        now += RAFT_SERVER_LIST_REUSE_MILLIS + 1L
        source.loadServers(reuseFetchedWithinMillis = RAFT_SERVER_LIST_REUSE_MILLIS)
        assertEquals(3, api.serversAuthorizations.size, "past the window the panel asks again")
        source.restoreSession()
        assertEquals(3, api.serversAuthorizations.size, "the panel's fetch counts as fresh for the restore")
    }

    @Test
    fun aRestoreWhoseServerListTimedOutDoesNotCountAsFetched() = runBlocking {
        var now = 1_000L
        var hang = true
        val api = AuthDataSourceTest.FakeAuthApi(onServersRequest = { if (hang) kotlinx.coroutines.awaitCancellation() })
        val source =
            SharedAuthDataSource(transport = api, sessionStore = InMemoryRaftAuthSessionStore(session()))
                .apply {
                    nowMillis = { now }
                    restoreServerListBudgetMillis = 50L
                }

        source.restoreSession()
        hang = false
        now += 100L
        source.loadServers(reuseFetchedWithinMillis = RAFT_SERVER_LIST_REUSE_MILLIS)
        assertEquals(2, api.serversAuthorizations.size, "the cached list stood in; the panel still reloads")
    }

    private fun session(): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@slock.ai"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = "server-1",
            selectedServerSlug = "slock",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Slock", slug = "slock")),
        )
}
