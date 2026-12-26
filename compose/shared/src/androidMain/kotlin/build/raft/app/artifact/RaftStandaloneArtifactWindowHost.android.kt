package build.raft.app

internal actual fun raftPlatformSupportsStandaloneArtifactWindow(): Boolean = false

internal actual fun raftPlatformOpenArtifactInNewWindow(request: RaftStandaloneArtifactWindowRequest): Boolean = false

internal actual fun raftPlatformUpdateStandaloneArtifactWindow(
    shellInstanceId: String,
    artifactId: String,
    version: Int?,
    title: String?,
) = Unit

internal actual fun raftPlatformForegroundMainShellForServer(serverId: String?) = Unit

internal actual fun raftPlatformDismissAllStandaloneArtifactWindows(reason: String) = Unit
