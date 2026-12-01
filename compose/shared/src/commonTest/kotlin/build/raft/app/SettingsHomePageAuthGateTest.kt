package build.raft.app

import build.raft.app.data.SharedAuthGateIntent
import build.raft.app.data.SharedAuthGateState
import build.raft.app.data.SharedAuthReadyPhase
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.settings.AppShellBootstrapAuthDecision
import build.raft.app.settings.AppShellBootstrapAuthSignal
import build.raft.app.settings.appShellAuthoritativeHomeStartAllowed
import build.raft.app.settings.appShellBootstrapAuthDecision
import build.raft.app.settings.appShellCanRenderCachedHomePreview
import build.raft.app.settings.appShellHomeConversationOpenAllowed
import build.raft.app.settings.DeferredHomeConversationOpenMaxWaitMs
import build.raft.app.settings.deferredHomeConversationOpenReplayable
import build.raft.app.settings.shouldApplyHomeAuthErrorGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsHomePageAuthGateTest {
    @Test
    fun homeAuthErrorDoesNotOverrideRestore() {
        assertFalse(
            shouldApplyHomeAuthErrorGate(
                errorCode = "unauthenticated",
                authGateState = SharedAuthGateState.Restoring,
                cachedSession = null
            )
        )
    }

    @Test
    fun homeAuthErrorAppliesOnlyAfterSessionIsConfirmedMissing() {
        assertTrue(
            shouldApplyHomeAuthErrorGate(
                errorCode = "unauthenticated",
                authGateState = SharedAuthGateState.AuthRequired,
                cachedSession = null
            )
        )
    }

    @Test
    fun restoringBootstrapStillProcessesNonReplayableAuthSignals() {
        assertEquals(
            AppShellBootstrapAuthDecision(
                intent = SharedAuthGateIntent.SignedOut,
                resetSessionState = true
            ),
            appShellBootstrapAuthDecision(AppShellBootstrapAuthSignal.SessionInvalidated)
        )
        assertEquals(
            AppShellBootstrapAuthDecision(
                intent = SharedAuthGateIntent.Restore,
                resetSessionState = true
            ),
            appShellBootstrapAuthDecision(
                AppShellBootstrapAuthSignal.SessionChanged,
                identityChanged = true
            )
        )
        assertEquals(
            AppShellBootstrapAuthDecision(
                intent = SharedAuthGateIntent.RefreshSilently,
                resetSessionState = false
            ),
            appShellBootstrapAuthDecision(AppShellBootstrapAuthSignal.BindingMetadataChanged)
        )
    }

    @Test
    fun cachedHomePreviewRequiresExactIdentityAndAllowsOnlyUnresolvedAdmission() {
        val session = storedSession()
        val state = cachedHomeState(session)
        val pending =
            SharedAuthGateState.Ready(
                session,
                phase = SharedAuthReadyPhase.CachedRestorePending
            )
        val identity = ServerSetupAdmissionIdentity("env", session.user.id, "server-1", "generation:1")
        val admitted = ServerSetupAdmissionState.Admitted(identity, setupProjection(blocksChat = false))
        // admission state -> preview during CachedRestorePending / CachedRestoreCompleted
        val cases = listOf(
            Triple<ServerSetupAdmissionState?, Boolean, Boolean>(null, true, true),
            Triple(ServerSetupAdmissionState.Loading(identity), true, true),
            Triple(admitted, true, false),
            Triple(ServerSetupAdmissionState.Blocked(identity, setupProjection(blocksChat = true)), false, false),
            // A failed check lets Home through; only a failure while setup is showing takes the screen.
            Triple(ServerSetupAdmissionState.Failed(identity, build.raft.app.data.ScreenError("offline")), true, false),
            Triple(
                ServerSetupAdmissionState.Failed(identity, build.raft.app.data.ScreenError("offline"), duringSetup = true),
                false,
                false,
            ),
        )
        for ((admission, pendingPreview, completedPreview) in cases) {
            assertEquals(
                pendingPreview,
                appShellCanRenderCachedHomePreview(
                    readySession = session,
                    readyPhase = SharedAuthReadyPhase.CachedRestorePending,
                    setupAdmissionState = admission,
                    readyServerId = "server-1",
                    state = state
                ),
                "pending $admission"
            )
            assertEquals(
                completedPreview,
                appShellCanRenderCachedHomePreview(
                    readySession = session,
                    readyPhase = SharedAuthReadyPhase.CachedRestoreCompleted,
                    setupAdmissionState = admission,
                    readyServerId = "server-1",
                    state = state
                ),
                "completed $admission"
            )
        }
        assertFalse(
            appShellCanRenderCachedHomePreview(
                readySession = session.copy(user = session.user.copy(id = "other-user")),
                readyPhase = SharedAuthReadyPhase.CachedRestorePending,
                readyServerId = "server-1",
                state = state
            )
        )
        assertFalse(appShellAuthoritativeHomeStartAllowed(pending, setupAdmissionAllowsHome = true))
        assertTrue(
            appShellAuthoritativeHomeStartAllowed(
                SharedAuthGateState.Ready(session),
                setupAdmissionAllowsHome = true
            )
        )
    }

    private fun storedSession(
        userId: String = "user-1",
        selectedServerId: String = "server-1",
        accessToken: String = "access-token"
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = userId, email = "user@slock.ai", displayName = "Artin"),
            accessToken = accessToken,
            refreshToken = "refresh-token",
            selectedServerId = selectedServerId,
            selectedServerSlug = "slock",
            servers = listOf(StoredAuthServer(id = selectedServerId, name = "Slock", slug = "slock"))
        )

    private fun cachedHomeState(session: StoredAuthSession): SharedHomeState {
        val serverId = ServerId(session.currentServerId!!)
        val snapshot =
            HomeSnapshot(
                server = ServerSummary(serverId, "Slock"),
                currentMember =
                    MemberProfile(
                        id = MemberId(session.user.id),
                        displayName = session.user.bestDisplayName,
                        handle = session.user.email,
                        kind = MemberKind.Human
                    ),
                channels = emptyList(),
                directMessages = emptyList(),
                unreadTotal = 0
            )
        return SharedHomeState(
            content =
                SharedHomeContentState.Content(
                    snapshot = snapshot,
                    session = session,
                    contentRefreshing = true,
                    isDurableIdentityCache = true
                )
        )
    }

    @Test
    fun cachedHomeConversationOpensWhileRestoreIsStillConfirming() {
        // Hands e486495b: tapping a channel in the cached Home during CachedRestorePending did nothing.
        assertTrue(appShellHomeConversationOpenAllowed(authoritativeHomeStartAllowed = false, cachedRestoreUsable = true))
        assertTrue(appShellHomeConversationOpenAllowed(authoritativeHomeStartAllowed = true, cachedRestoreUsable = false))
        // No usable cache and no confirmed authority (mismatched account, blocked admission): still dropped.
        assertFalse(appShellHomeConversationOpenAllowed(authoritativeHomeStartAllowed = false, cachedRestoreUsable = false))
    }

    @Test
    fun networkRefreshedHomeStaysUsableWhileRestoreIsStillConfirming() {
        // Hands 6134cf15: after a network outage, auth/me stayed in flight for 20s while Home had
        // already refreshed from the network; the refresh cleared isDurableIdentityCache, so every
        // tap on a channel or DM was dropped (home_authority_pending) until the app was restarted.
        val session = storedSession()
        val cached = cachedHomeState(session)
        val refreshed =
            cached.copy(
                content =
                    (cached.content as SharedHomeContentState.Content).copy(
                        contentRefreshing = false,
                        isDurableIdentityCache = false,
                        needsNetworkRefresh = false
                    )
            )
        fun usable(
            state: SharedHomeState,
            phase: SharedAuthReadyPhase = SharedAuthReadyPhase.CachedRestorePending,
            readySession: StoredAuthSession = session,
            admission: ServerSetupAdmissionState? = null,
        ) = appShellCanRenderCachedHomePreview(
            readySession = readySession,
            readyPhase = phase,
            setupAdmissionState = admission,
            readyServerId = "server-1",
            state = state,
            requireDurableCache = false
        )
        assertTrue(usable(cached))
        assertTrue(usable(refreshed))
        assertTrue(appShellHomeConversationOpenAllowed(authoritativeHomeStartAllowed = false, cachedRestoreUsable = usable(refreshed)))
        // The cached-preview renderer still requires the durable cache.
        assertFalse(
            appShellCanRenderCachedHomePreview(
                readySession = session,
                readyPhase = SharedAuthReadyPhase.CachedRestorePending,
                readyServerId = "server-1",
                state = refreshed
            )
        )
        // Identity, confirmed-session and blocked-admission guards still hold for refreshed content.
        assertFalse(usable(refreshed, readySession = session.copy(user = session.user.copy(id = "other-user"))))
        assertFalse(usable(refreshed, phase = SharedAuthReadyPhase.Confirmed))
        val identity = ServerSetupAdmissionIdentity("env", session.user.id, "server-1", "generation:1")
        assertFalse(
            usable(
                refreshed,
                admission = ServerSetupAdmissionState.Blocked(identity, setupProjection(blocksChat = true))
            )
        )
    }

    @Test
    fun homeTapHeldDuringRestoreOpensOnceAllowedUnlessItWaitedTooLong() {
        // Hands 6134cf15: a held tap opens when the gate allows it, within the restore deadline.
        assertTrue(deferredHomeConversationOpenReplayable(0))
        assertTrue(deferredHomeConversationOpenReplayable(build.raft.app.data.CachedRestoreConfirmDeadlineMs + 1_000))
        assertTrue(deferredHomeConversationOpenReplayable(DeferredHomeConversationOpenMaxWaitMs))
        assertFalse(deferredHomeConversationOpenReplayable(DeferredHomeConversationOpenMaxWaitMs + 1))
    }

    private fun setupProjection(blocksChat: Boolean) =
        build.raft.app.data.ServerSetupProjection(
            surface = if (blocksChat) "computer_runtime" else "complete",
            phase = if (blocksChat) "in_progress" else "complete",
            currentStep = null,
            blocksChat = blocksChat,
            allowedExits = emptySet(),
            gateReason = null,
        )
}
