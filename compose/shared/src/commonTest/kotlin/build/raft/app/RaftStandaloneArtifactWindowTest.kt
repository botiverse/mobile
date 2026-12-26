package build.raft.app

import build.raft.app.compat.json.JSONObject
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.settings.settingsWebViewAuthStorageMutations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftStandaloneArtifactWindowTest {
    private val env = "https://api-aws-staging.botiverse.dev/api"
    private val web = "https://raft-app-staging.botiverse.dev"
    private val owner = AuthenticatedRouteOwner(environmentId = env, accountId = "user-1", serverId = "srv-pinned")

    private fun session(
        userId: String = "user-1",
        servers: List<StoredAuthServer> =
            listOf(
                StoredAuthServer(id = "srv-other", name = "Other", slug = "other"),
                StoredAuthServer(id = "srv-pinned", name = "Pinned", slug = "pinned"),
            ),
        selectedServerId: String? = "srv-other",
        selectedServerSlug: String? = "other",
    ): StoredAuthSession =
        StoredAuthSession(
            accessToken = "tok-1",
            refreshToken = "ref-1",
            user = StoredAuthUser(id = userId, email = "u@example.com", displayName = "U"),
            servers = servers,
            selectedServerId = selectedServerId,
            selectedServerSlug = selectedServerSlug,
        )

    @Test
    fun coldRestoreHydratesPinnedServerWhenEnvAccountAndMembershipMatch() {
        val result =
            resolveStandaloneArtifactColdRestore(
                expectedOwner = owner,
                activeEnvironmentId = "$env/",
                webBaseUrl = web,
                session = session(selectedServerId = "srv-other"),
            )
        val ready = assertIs<RaftStandaloneArtifactColdRestoreResult.Ready>(result)
        assertEquals("srv-pinned", ready.scope.serverId)
        assertEquals("user-1", ready.scope.accountId)
        assertEquals(web, ready.scope.webOrigin)
    }

    @Test
    fun coldRestoreShowsUnavailableWhenPinnedServerRemovedAndNeverFallsBackToSelectedServer() {
        val result =
            resolveStandaloneArtifactColdRestore(
                expectedOwner = owner,
                activeEnvironmentId = env,
                webBaseUrl = web,
                session =
                    session(
                        servers = listOf(StoredAuthServer(id = "srv-other", name = "Other", slug = "other")),
                        selectedServerId = "srv-other",
                    ),
            )
        val removed = assertIs<RaftStandaloneArtifactColdRestoreResult.ServerRemoved>(result)
        assertEquals("srv-pinned", removed.expectedOwner.serverId)
    }

    @Test
    fun coldRestoreClosesWindowOnSignedOutOrAccountOrEnvironmentMismatch() {
        assertIs<RaftStandaloneArtifactColdRestoreResult.CloseWindow>(
            resolveStandaloneArtifactColdRestore(owner, env, web, session = null),
        ).also { assertEquals("signed_out", it.reason) }

        assertIs<RaftStandaloneArtifactColdRestoreResult.CloseWindow>(
            resolveStandaloneArtifactColdRestore(owner, env, web, session = session(userId = "user-2")),
        ).also { assertEquals("account_mismatch", it.reason) }

        assertIs<RaftStandaloneArtifactColdRestoreResult.CloseWindow>(
            resolveStandaloneArtifactColdRestore(owner, "https://api.raft.build/api", web, session = session()),
        ).also { assertEquals("environment_mismatch", it.reason) }

        assertIs<RaftStandaloneArtifactColdRestoreResult.CloseWindow>(
            resolveStandaloneArtifactColdRestore(null, env, web, session = session()),
        ).also { assertEquals("missing_route_owner", it.reason) }
    }

    @Test
    fun standaloneWindowSuppressesFloatWindowAndPreservesSharedLastServerSlug() {
        assertFalse(raftArtifactViewerOffersFloatWindow(inColumn = false, supportsInAppBrowser = true, standaloneWindow = true))
        assertTrue(raftArtifactViewerOffersFloatWindow(inColumn = false, supportsInAppBrowser = true, standaloneWindow = false))

        val mutationsWithoutSlug = settingsWebViewAuthStorageMutations(session(), includeLastServerSlug = false)
        assertTrue(mutationsWithoutSlug.none { it.key == "slock_last_server_slug" })
        assertTrue(mutationsWithoutSlug.any { it.key == "slock_access_token" && it.value == "tok-1" })

        val mutationsWithSlug = settingsWebViewAuthStorageMutations(session(), includeLastServerSlug = true)
        assertTrue(mutationsWithSlug.any { it.key == "slock_last_server_slug" && it.value == "other" })
    }

    @Test
    fun standalonePageDataFlagsParseCleanly() {
        val empty = JSONObject()
        assertFalse(empty.raftArtifactViewerIsStandaloneWindow())
        assertNull(empty.raftArtifactViewerInitialTitleOrNull())

        val standalone =
            JSONObject()
                .put(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_KEY, true)
                .put("artifactTitle", "  Roadmap  ")
        assertTrue(standalone.raftArtifactViewerIsStandaloneWindow())
        assertEquals("Roadmap", standalone.raftArtifactViewerInitialTitleOrNull())
    }
}
