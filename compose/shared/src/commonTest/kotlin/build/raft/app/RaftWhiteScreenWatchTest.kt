package build.raft.app

import build.raft.app.data.SharedAuthGateState
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.resources.Res
import build.raft.app.resources.auth_error_restore_session
import build.raft.app.resources.desc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftWhiteScreenWatchTest {
    private val sampleSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.test", displayName = "User"),
            accessToken = "access",
            refreshToken = "refresh",
            selectedServerId = "server-a",
            servers = listOf(StoredAuthServer(id = "server-a", name = "A", slug = "a")),
        )

    @Test
    fun authRedirectAndBootstrapStatesReportSessionNeverData() {
        assertEquals(
            RaftWhiteScreenStage.Session,
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.AuthRequired,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertEquals(
            RaftWhiteScreenStage.Session,
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.ProfileSetupRequired(sampleSession),
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertEquals(
            RaftWhiteScreenStage.Session,
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.BootstrapRecoveryRequired(sampleSession),
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertEquals(
            RaftWhiteScreenStage.Session,
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.Restoring,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
    }

    @Test
    fun interactiveAuthGateScreensCountAsReadyContent() {
        assertNull(
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.ServerRequired(sampleSession),
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.EmailVerificationRequired(sampleSession),
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.Error(Res.string.auth_error_restore_session.desc()),
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
    }

    @Test
    fun readyHomeStillReportsDataWhileLoadingAndClearsWhenReadyOrOnOtherTabs() {
        val ready = SharedAuthGateState.Ready(sampleSession)
        assertEquals(
            RaftWhiteScreenStage.Data,
            appShellWhiteScreenStage(
                authGateState = ready,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = ready,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = true,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = ready,
                cachedHomePreview = false,
                selectedTab = "activity",
                homeContentReady = false,
            ),
        )
        assertEquals(
            RaftWhiteScreenStage.Data,
            appShellWhiteScreenStage(
                authGateState = ready,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = true,
                setupAdmissionBlocking = true,
                setupAdmissionShowingUi = false,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = ready,
                cachedHomePreview = false,
                selectedTab = "home",
                homeContentReady = false,
                setupAdmissionBlocking = true,
                setupAdmissionShowingUi = true,
            ),
        )
        assertNull(
            appShellWhiteScreenStage(
                authGateState = SharedAuthGateState.Restoring,
                cachedHomePreview = true,
                selectedTab = "home",
                homeContentReady = true,
            ),
        )
    }

    @Test
    fun watchStopsWhenAuthRedirectAlreadyHidAppShell() {
        assertTrue(appShellWhiteScreenWatchActive(SharedAuthGateState.AuthRequired, pageVisible = true))
        assertFalse(appShellWhiteScreenWatchActive(SharedAuthGateState.AuthRequired, pageVisible = false))
        assertTrue(appShellWhiteScreenWatchActive(SharedAuthGateState.ProfileSetupRequired(sampleSession), pageVisible = true))
        assertFalse(appShellWhiteScreenWatchActive(SharedAuthGateState.ProfileSetupRequired(sampleSession), pageVisible = false))
        assertTrue(appShellWhiteScreenWatchActive(SharedAuthGateState.Restoring, pageVisible = false))
        assertTrue(appShellWhiteScreenWatchActive(SharedAuthGateState.Ready(sampleSession), pageVisible = false))
    }
}
