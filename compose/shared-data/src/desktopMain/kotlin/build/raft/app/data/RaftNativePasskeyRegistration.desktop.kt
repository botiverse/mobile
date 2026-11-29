package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import androidx.compose.runtime.Composable

@RaftCoreInternalApi actual fun raftNativePasskeyRegistrationAvailable(): Boolean = false

private val unsupportedRegistration = RaftNativePasskeyRegistration { RaftNativePasskeyRegistrationResult.Unsupported }

@Composable
@RaftCoreInternalApi actual fun rememberRaftNativePasskeyRegistration(): RaftNativePasskeyRegistration = unsupportedRegistration
