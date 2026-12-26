package build.raft.app

import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.normalizedOrNull

/**
 * Identity-only request to open an Artifact in its own independent platform window (iPadOS
 * `UIWindowScene`, `#proj-mobile:#742`).
 */
internal data class RaftStandaloneArtifactWindowRequest(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val artifactId: String,
    val canonicalArtifactId: String,
    val version: Int? = null,
    val conversationId: String? = null,
    val title: String? = null,
    val openingPanel: String? = null,
    val openingCommentId: String? = null,
)

/**
 * Outcome of hydrating a cold-restored standalone Artifact window before the main AppShell boots
 * (`#proj-mobile:#742`): never falls back to `session.selectedServerId`.
 */
internal sealed interface RaftStandaloneArtifactColdRestoreResult {
    data class Ready(val scope: RaftArtifactViewerScope) : RaftStandaloneArtifactColdRestoreResult

    /** Account no longer has access to the pinned server: show Unavailable with Close Window. */
    data class ServerRemoved(val expectedOwner: AuthenticatedRouteOwner) : RaftStandaloneArtifactColdRestoreResult

    /** Signed out, environment changed, account changed, or corrupt route owner: destroy window. */
    data class CloseWindow(val reason: String) : RaftStandaloneArtifactColdRestoreResult
}

internal fun resolveStandaloneArtifactColdRestore(
    expectedOwner: AuthenticatedRouteOwner?,
    activeEnvironmentId: String?,
    webBaseUrl: String?,
    session: StoredAuthSession?,
): RaftStandaloneArtifactColdRestoreResult {
    val owner = expectedOwner?.normalizedOrNull()
        ?: return RaftStandaloneArtifactColdRestoreResult.CloseWindow("missing_route_owner")
    val currentEnv = activeEnvironmentId?.trim()?.trimEnd('/').orEmpty()
    if (currentEnv.isEmpty() || currentEnv != owner.environmentId) {
        return RaftStandaloneArtifactColdRestoreResult.CloseWindow("environment_mismatch")
    }
    val activeSession = session
        ?: return RaftStandaloneArtifactColdRestoreResult.CloseWindow("signed_out")
    if (activeSession.user.id.trim() != owner.accountId) {
        return RaftStandaloneArtifactColdRestoreResult.CloseWindow("account_mismatch")
    }
    val hasPinnedServer = activeSession.servers.any { it.id.trim() == owner.serverId }
    if (!hasPinnedServer) {
        return RaftStandaloneArtifactColdRestoreResult.ServerRemoved(owner)
    }
    val scope = RaftArtifactViewerScope.of(webBaseUrl, owner)
        ?: return RaftStandaloneArtifactColdRestoreResult.CloseWindow("invalid_scope")
    return RaftStandaloneArtifactColdRestoreResult.Ready(scope)
}

/**
 * Whether this host can open an Artifact in its own independent window (iPad / iPad app on Apple
 * Silicon Mac with multi-scene support; explicitly false on iPhone, iPhone Duo, Android, Desktop).
 */
internal expect fun raftPlatformSupportsStandaloneArtifactWindow(): Boolean

/**
 * Activates an independent platform window for [request] (or brings an existing window for the
 * same `(environment, account, server, canonicalArtifactId)` to the foreground). Returns true once
 * the activation request has been dispatched.
 */
internal expect fun raftPlatformOpenArtifactInNewWindow(request: RaftStandaloneArtifactWindowRequest): Boolean

/**
 * Updates live metadata (`windowScene.title`, `scene.userActivity`, deduplication index) for a
 * standalone Artifact window after summary title load or an in-place switch to another Artifact.
 */
internal expect fun raftPlatformUpdateStandaloneArtifactWindow(
    shellInstanceId: String,
    artifactId: String,
    version: Int?,
    title: String?,
)

/**
 * Brings an existing main shell window to the foreground (preferring one showing [serverId]) when
 * the user follows a message/conversation link from a standalone Artifact window.
 */
internal expect fun raftPlatformForegroundMainShellForServer(serverId: String?)

/**
 * Destroys every open standalone Artifact window (including backgrounded scenes) on sign-out or
 * account switch so no orphan or stale-session window survives.
 */
internal expect fun raftPlatformDismissAllStandaloneArtifactWindows(reason: String)
