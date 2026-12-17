package build.raft.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides

/**
 * Whether [MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY] is on: the server's evaluation for
 * [serverId] (false when unresolved, missing, or without a server), then the process-local
 * diagnostics override [registry] (ForceOn / ForceOff win while diagnostics are entitled).
 *
 * Read-only, so it is safe in composition: it never records a decision in [registry].
 */
internal fun resolveRaftIosNativeTextInputFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String,
): Boolean {
    val normalizedServerId = serverId.trim()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isEnabled(ServerId(normalizedServerId), MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY) == true
    val snapshot = registry.snapshot(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/**
 * Records the flag's decision for the diagnostics page (`registry.decide`), only when diagnostics
 * are entitled and the scope is complete. Call it from an effect, never from composition.
 */
internal fun recordRaftIosNativeTextInputFlagDecision(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
) {
    val scope =
        DiagnosticFeatureFlagScope(
            environmentId = environmentId.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim(),
        )
    if (!scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) return
    if (!registry.snapshot(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isEnabled(ServerId(scope.serverId), MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY) == true
    registry.decide(key = MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/** [MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY] for the session's current server, recomputed when it can change. */
@Composable
internal fun rememberRaftIosNativeTextInputFlag(): Boolean {
    val provider = RaftSharedStoreRegistry.currentOrNull() ?: return false
    val flags = provider.serverFeatureFlags
    val flagRevision by flags.snapshotRevision.collectAsState()
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    var sessionRevision by remember(provider) { mutableLongStateOf(0L) }
    LaunchedEffect(provider) {
        provider.authStore.sessionChanges.collect { sessionRevision += 1L }
    }
    val scope = remember(provider, sessionRevision) { readRaftIosNativeTextInputScope(provider) }
    LaunchedEffect(provider, scope, flagRevision) {
        recordRaftIosNativeTextInputFlagDecision(
            serverFeatureFlags = flags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            environmentId = scope.environmentId,
            accountId = scope.accountId,
            serverId = scope.serverId,
        )
    }
    return remember(provider, scope, flagRevision, overrideRevision) {
        resolveRaftIosNativeTextInputFlag(flags, ProcessDiagnosticFeatureFlagOverrides.registry, scope.serverId)
    }
}

private fun readRaftIosNativeTextInputScope(provider: RaftSharedStoreProvider): DiagnosticFeatureFlagScope {
    val session = runCatching { provider.authStore.readCommittedSessionSnapshot() }.getOrNull()
    val serverId =
        session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.servers?.firstOrNull()?.id?.trim().orEmpty()
    val environmentId = runCatching { provider.apiEnvironmentStore.current().apiBaseUrl }.getOrDefault("")
    return DiagnosticFeatureFlagScope(
        environmentId = environmentId.trim().trimEnd('/'),
        accountId = session?.user?.id?.trim().orEmpty(),
        serverId = serverId,
    )
}
