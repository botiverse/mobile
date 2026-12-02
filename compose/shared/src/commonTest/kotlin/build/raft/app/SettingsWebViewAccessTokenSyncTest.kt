package build.raft.app

import build.raft.app.data.AuthSessionEvent
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.settings.RAFT_WEBVIEW_SIGNED_OUT_RELOAD_GUARD_KEY
import build.raft.app.settings.RAFT_WEBVIEW_SIGNED_OUT_RELOAD_WINDOW_MS
import build.raft.app.settings.SettingsWebViewAccessTokenFence
import build.raft.app.settings.SettingsWebViewAuthSnapshot
import build.raft.app.settings.SettingsWebViewAuthSnapshotReducer
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.settingsWebViewRuntimeAccessTokenJavaScript
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsWebViewAccessTokenSyncTest {
    @Test
    fun subscriptionReconcileClosesReadToCollectGapWithLatestCanonicalToken() {
        var allocatedGeneration = 0L
        val reducer = SettingsWebViewAuthSnapshotReducer { ++allocatedGeneration }
        val latest = session(accessToken = "access-after-gap")

        val snapshot = reducer.reconcileSubscription(latest)

        assertEquals("access-after-gap", snapshot.session?.accessToken)
        assertEquals(1L, snapshot.sessionGeneration)
        assertNull(snapshot.event)
        assertTrue(snapshot.hydrated)
    }

    @Test
    fun authSnapshotRemainsUnhydratedUntilReconcileOrEventMarksSignedOutOrSignedIn() {
        val unhydrated = SettingsWebViewAuthSnapshot()
        assertFalse(unhydrated.hydrated)
        assertNull(unhydrated.session)

        var allocatedGeneration = 0L
        val reducer = SettingsWebViewAuthSnapshotReducer { ++allocatedGeneration }

        val signedOut = reducer.reconcileSubscription(null)
        assertTrue(signedOut.hydrated)
        assertNull(signedOut.session)
        assertEquals(0L, signedOut.sessionGeneration)

        val signedIn = reducer.reconcileSubscription(session())
        assertTrue(signedIn.hydrated)
        assertEquals("user-1", signedIn.session?.user?.id)
        assertEquals(1L, signedIn.sessionGeneration)

        val cleared = AuthSessionEvent.Cleared(5, build.raft.app.data.AuthSessionClearReason.Logout)
        assertTrue(reducer.admit(cleared))
        val afterLogout = reducer.reduceAccepted(null, cleared)
        assertTrue(afterLogout.hydrated)
        assertNull(afterLogout.session)
        assertEquals(0L, afterLogout.sessionGeneration)
    }

    @Test
    fun eventGenerationMaxAdvanceRejectsLateAuthenticatedWithoutEpochRebuild() {
        var allocatedGeneration = 0L
        val reducer = SettingsWebViewAuthSnapshotReducer { ++allocatedGeneration }
        val initial = session()
        val initialSnapshot = reducer.reconcileSubscription(initial)
        assertEquals(1L, initialSnapshot.sessionGeneration)

        val rotation = AuthSessionEvent.TokensRotated(20)
        assertTrue(reducer.admit(rotation))
        val rotated = reducer.reduceAccepted(initial.copy(accessToken = "access-2"), rotation)
        assertEquals(1L, rotated.sessionGeneration)
        assertEquals(rotation, rotated.event)

        assertFalse(reducer.admit(AuthSessionEvent.Authenticated(19)))
        assertEquals(1L, allocatedGeneration)

        val authenticated = AuthSessionEvent.Authenticated(21)
        assertTrue(reducer.admit(authenticated))
        val rebound = reducer.reduceAccepted(initial.copy(accessToken = "access-3"), authenticated)
        assertEquals(2L, rebound.sessionGeneration)
        assertEquals(authenticated, rebound.event)
    }

    @Test
    fun runtimeScriptPublishesFrozenAccessOnlyMetadataAfterStorageWrite() {
        val script =
            settingsWebViewRuntimeAccessTokenJavaScript(
                accessToken = "access-next",
                accountId = "user-1",
                serverId = "server-1",
                sessionGeneration = 42,
                webViewGeneration = 7,
                sequence = 3,
            )

        assertContains(script, "slock_access_token")
        assertContains(script, "access-next")
        assertContains(script, "raft:host-access-token-updated")
        assertContains(script, "accountId: \"user-1\"")
        assertContains(script, "serverId: \"server-1\"")
        assertContains(script, "sessionGeneration: 42")
        assertContains(script, "webViewGeneration: 7")
        assertContains(script, "sequence: 3")
        assertTrue(script.indexOf("localStorage.setItem") < script.indexOf("raft:host-access-token-updated"))
        assertFalse(script.contains("raft-native-webview-v1"))
        assertFalse(script.contains("slock_refresh_token"))
        assertFalse(script.contains("refresh-next"))
    }

    @Test
    fun readySameBindingAcceptsRotationsWithStableBindingAndAdvancingSequence() {
        val initial = session(accessToken = "access-1")
        val fence = fence(initial)

        assertNull(fence.onDocumentReady(initial))
        val first =
            fence.onAuthEvent(
                AuthSessionEvent.TokensRotated(generation = 10),
                initial.copy(accessToken = "access-2", refreshToken = "refresh-2"),
            )
        val second =
            fence.onAuthEvent(
                AuthSessionEvent.TokensRotated(generation = 11),
                initial.copy(accessToken = "access-2", refreshToken = "refresh-3"),
            )

        assertEquals(10L, first?.authMutationGeneration)
        assertEquals("access-2", first?.accessToken)
        assertEquals("user-1", first?.accountId)
        assertEquals("server-1", first?.serverId)
        assertEquals(42L, first?.sessionGeneration)
        assertEquals(7L, first?.webViewGeneration)
        assertEquals(1L, first?.sequence)
        assertEquals(11L, second?.authMutationGeneration)
        assertEquals("access-2", second?.accessToken)
        assertEquals(42L, second?.sessionGeneration)
        assertEquals(7L, second?.webViewGeneration)
        assertEquals(2L, second?.sequence)
    }

    @Test
    fun loadingRotationIsRetainedUntilSettledDocumentAndThenDeliveredExactlyOnce() {
        val initial = session()
        val fence = fence(initial)
        val rotated = initial.copy(accessToken = "access-2", refreshToken = "refresh-2")

        assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(10), rotated))
        val replay = fence.onDocumentReady(rotated)
        assertEquals(10L, replay?.authMutationGeneration)
        assertEquals(1L, replay?.sequence)
        assertNull(fence.onDocumentReady(rotated))
        assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(10), rotated))
        assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(9), rotated))
        fence.onDocumentLoading()
        assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(11), rotated))
        assertEquals(11L, fence.onDocumentReady(rotated)?.authMutationGeneration)
        assertNull(fence.onDocumentReady(rotated))
    }

    @Test
    fun detachedDispatchIsRetainedOnlyForTheSameActiveBinding() {
        val initial = session()
        val fence = fence(initial)
        assertNull(fence.onDocumentReady(initial))
        val update =
            fence.onAuthEvent(
                AuthSessionEvent.TokensRotated(10),
                initial.copy(accessToken = "access-2", refreshToken = "refresh-2"),
            ) ?: error("expected ready update")

        fence.onDispatchFailed(update)
        assertEquals(update, fence.onDocumentReady(initial))
        fence.onDispatchFailed(update)
        fence.detach()
        assertNull(fence.onDocumentReady(initial))
    }

    @Test
    fun logoutLoginAbaCannotReuseTheRetiredHostBinding() {
        val initial = session()
        val oldFence = fence(initial, sessionGeneration = 42L, webViewGeneration = 7L)
        assertNull(oldFence.onDocumentReady(initial))
        oldFence.detach()
        assertNull(
            oldFence.onAuthEvent(
                AuthSessionEvent.TokensRotated(999),
                initial.copy(accessToken = "stale-access"),
            )
        )

        val newFence = fence(initial, sessionGeneration = 43L, webViewGeneration = 8L)
        assertNull(newFence.onDocumentReady(initial))
        val fresh =
            newFence.onAuthEvent(
                AuthSessionEvent.TokensRotated(1000),
                initial.copy(accessToken = "fresh-access"),
            )
        assertEquals(43L, fresh?.sessionGeneration)
        assertEquals(8L, fresh?.webViewGeneration)
        assertEquals("fresh-access", fresh?.accessToken)
    }

    @Test
    fun accountServerClearAndDetachFencesFailClosed() {
        val initial = session()

        fence(initial).also { fence ->
            assertNull(fence.onDocumentReady(initial))
            assertNull(
                fence.onAuthEvent(
                    AuthSessionEvent.TokensRotated(2),
                    session(userId = "user-2", accessToken = "wrong-account"),
                )
            )
            assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(3), initial.copy(accessToken = "late")))
        }
        fence(initial).also { fence ->
            assertNull(fence.onDocumentReady(initial))
            assertNull(
                fence.onAuthEvent(
                    AuthSessionEvent.BindingMetadataChanged(2),
                    session(serverId = "server-2", accessToken = "wrong-server"),
                )
            )
            assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(3), initial.copy(accessToken = "late")))
        }
        fence(initial).also { fence ->
            assertNull(fence.onDocumentReady(initial))
            assertNull(fence.onAuthEvent(AuthSessionEvent.Cleared(2, build.raft.app.data.AuthSessionClearReason.Logout), null))
            assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(3), initial.copy(accessToken = "late")))
        }
        fence(initial).also { fence ->
            assertNull(fence.onDocumentReady(initial))
            fence.detach()
            assertNull(fence.onAuthEvent(AuthSessionEvent.TokensRotated(2), initial.copy(accessToken = "late")))
        }
    }

    @Test
    fun productionSurfacesHaveStableDiagnosticsIdentity() {
        assertEquals(
            listOf("onboarding", "computers", "billing", "marketplace", "administration", "im-bridges", "app-authorizations", "release-notes", "account-deletion", "data-privacy", "artifact-viewer", "web-page"),
            SettingsWebViewSurface.entries.map(SettingsWebViewSurface::diagnosticsName),
        )
    }

    @Test
    fun artifactRuntimeScriptGuardsOriginPathnameAndSignedOutReload() {
        val script =
            settingsWebViewRuntimeAccessTokenJavaScript(
                accessToken = "access-next",
                accountId = "user-1",
                serverId = "server-1",
                sessionGeneration = 42,
                webViewGeneration = 7,
                sequence = 5,
                webOrigin = "https://app.raft.build",
                allowedPathnameGuardJs = RAFT_ARTIFACT_VIEWER_ACCESS_TOKEN_PATH_GUARD_JS,
                reloadIfSignedOut = true,
                onlyIfMissingOrChanged = true,
            )
        val originGuard = "if (window.top !== window || window.location.origin !== \"https://app.raft.build\") return;"
        val originIndex = script.indexOf(originGuard)
        val pathIndex = script.indexOf(RAFT_ARTIFACT_VIEWER_ACCESS_TOKEN_PATH_GUARD_JS)
        val skipIndex = script.indexOf("if (previous === next) return;")
        val writeIndex = script.indexOf("localStorage.setItem")
        val eventIndex = script.indexOf("raft:host-access-token-updated")
        val reloadIndex = script.indexOf("window.location.reload()")
        assertTrue(originIndex >= 0, script)
        assertTrue(pathIndex > originIndex, script)
        assertTrue(skipIndex > pathIndex, script)
        assertTrue(writeIndex > skipIndex, script)
        assertTrue(eventIndex > writeIndex, script)
        assertTrue(reloadIndex > eventIndex, script)
        assertContains(script, RAFT_WEBVIEW_SIGNED_OUT_RELOAD_GUARD_KEY)
        assertContains(script, RAFT_WEBVIEW_SIGNED_OUT_RELOAD_WINDOW_MS.toString())
        assertContains(script, "raft-app-warm")
        assertFalse(script.contains("slock_refresh_token"))

        // Fail closed when a pathname guard is requested without a valid origin.
        assertEquals(
            "",
            settingsWebViewRuntimeAccessTokenJavaScript(
                accessToken = "access-next",
                accountId = "user-1",
                serverId = "server-1",
                sessionGeneration = 42,
                webViewGeneration = 7,
                sequence = 5,
                webOrigin = null,
                allowedPathnameGuardJs = RAFT_ARTIFACT_VIEWER_ACCESS_TOKEN_PATH_GUARD_JS,
                reloadIfSignedOut = true,
            ),
        )
    }

    @Test
    fun foregroundResumeAdvancesSequenceOnlyWhileActiveReadyAndSameBinding() {
        val initial = session(accessToken = "access-1")
        val fence = fence(initial)

        // Not ready yet: no resume push.
        assertNull(fence.onForegroundResume(initial))

        // Ready + same binding: advances monotonic sequence.
        assertNull(fence.onDocumentReady(initial))
        val first = fence.onForegroundResume(initial)
        assertEquals(1L, first?.sequence)
        assertEquals("access-1", first?.accessToken)

        // Next rotation continues monotonically after resume sequence.
        val rotated = fence.onAuthEvent(AuthSessionEvent.TokensRotated(10), initial.copy(accessToken = "access-2"))
        assertEquals(2L, rotated?.sequence)
        assertEquals("access-2", rotated?.accessToken)

        // Loading or different binding or detached: fail closed.
        fence.onDocumentLoading()
        assertNull(fence.onForegroundResume(initial.copy(accessToken = "access-2")))
        assertNull(fence.onDocumentReady(initial.copy(accessToken = "access-2")))
        assertNull(fence.onForegroundResume(session(userId = "user-2", accessToken = "other")))
        fence.detach()
        assertNull(fence.onForegroundResume(initial.copy(accessToken = "access-2")))
    }

    private fun session(
        userId: String = "user-1",
        serverId: String = "server-1",
        accessToken: String = "access-1",
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = userId, email = "$userId@example.test"),
            accessToken = accessToken,
            refreshToken = "refresh-1",
            selectedServerId = serverId,
            selectedServerSlug = serverId,
            servers = listOf(StoredAuthServer(id = serverId, name = serverId, slug = serverId)),
        )

    private fun fence(
        session: StoredAuthSession,
        sessionGeneration: Long = 42L,
        webViewGeneration: Long = 7L,
    ): SettingsWebViewAccessTokenFence =
        SettingsWebViewAccessTokenFence(
            initialSession = session,
            sessionGeneration = sessionGeneration,
            webViewGeneration = webViewGeneration,
        )
}
