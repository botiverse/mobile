package build.raft.app

import build.raft.app.data.artifactCanonicalId
import build.raft.app.shell.releaseRaftShellStoreScope

/**
 * Swift-implemented host for independent iPadOS Artifact `UIWindowScene` windows (`#proj-mobile:#742`),
 * registered at launch from `iOSApp.init()` via [RaftIosStandaloneArtifactWindowHost.bridge].
 */
interface RaftIosStandaloneArtifactWindowBridge {
    fun supportsStandaloneWindow(): Boolean

    fun openWindow(
        environmentId: String,
        accountId: String,
        serverId: String,
        artifactId: String,
        canonicalArtifactId: String,
        version: Int,
        conversationId: String?,
        title: String?,
        openingPanel: String?,
        openingCommentId: String?,
    ): Boolean

    fun updateWindow(
        shellInstanceId: String,
        artifactId: String,
        canonicalArtifactId: String,
        version: Int,
        title: String?,
    )

    fun foregroundMainShell(serverId: String?)

    fun dismissAll(reason: String)
}

/**
 * Process-level bridge holder between Kotlin shared code and `RaftIosArtifactWindowBridge` (Swift).
 */
object RaftIosStandaloneArtifactWindowHost {
    var bridge: RaftIosStandaloneArtifactWindowBridge? = null

    /**
     * Releases a disconnected or discarded standalone Artifact window's shell store scope and drops
     * any standalone keep-alive WebView slots tied to its `(serverId, canonicalArtifactId)`.
     */
    fun releaseStandaloneWindow(
        shellInstanceId: String,
        serverId: String?,
        artifactId: String?,
    ) {
        releaseRaftShellStoreScope(shellInstanceId = shellInstanceId, serverId = serverId)
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanArtifactId = artifactId?.trim()?.takeIf { it.isNotEmpty() }?.let(::artifactCanonicalId) ?: return
        RaftArtifactViewerMemory.cache.dropStandaloneSlots(cleanServerId, cleanArtifactId)
    }
}

internal actual fun raftPlatformSupportsStandaloneArtifactWindow(): Boolean =
    RaftIosStandaloneArtifactWindowHost.bridge?.supportsStandaloneWindow() == true

internal actual fun raftPlatformOpenArtifactInNewWindow(request: RaftStandaloneArtifactWindowRequest): Boolean =
    RaftIosStandaloneArtifactWindowHost.bridge?.openWindow(
        environmentId = request.environmentId,
        accountId = request.accountId,
        serverId = request.serverId,
        artifactId = request.artifactId,
        canonicalArtifactId = request.canonicalArtifactId,
        version = request.version ?: 0,
        conversationId = request.conversationId,
        title = request.title,
        openingPanel = request.openingPanel,
        openingCommentId = request.openingCommentId,
    ) == true

internal actual fun raftPlatformUpdateStandaloneArtifactWindow(
    shellInstanceId: String,
    artifactId: String,
    version: Int?,
    title: String?,
) {
    RaftIosStandaloneArtifactWindowHost.bridge?.updateWindow(
        shellInstanceId = shellInstanceId,
        artifactId = artifactId,
        canonicalArtifactId = artifactCanonicalId(artifactId),
        version = version ?: 0,
        title = title,
    )
}

internal actual fun raftPlatformForegroundMainShellForServer(serverId: String?) {
    RaftIosStandaloneArtifactWindowHost.bridge?.foregroundMainShell(serverId)
}

internal actual fun raftPlatformDismissAllStandaloneArtifactWindows(reason: String) {
    RaftIosStandaloneArtifactWindowHost.bridge?.dismissAll(reason)
}
