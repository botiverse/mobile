package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import build.raft.app.data.COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides

/**
 * Read-only evaluation of [COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY] for [serverId] plus local
 * Diagnostics override [registry]. Default OFF when unresolved or missing.
 */
internal fun resolveComputerAllowedUsersFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isComputerAllowedUsersEnabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordComputerAllowedUsersFlagDecision(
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
    if (!registry.snapshot(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isComputerAllowedUsersEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides
 * (ForceOn / ForceOff / Server), triggering zero extra network fetches.
 */
@Composable
internal fun rememberComputerAllowedUsersFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordComputerAllowedUsersFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveComputerAllowedUsersFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}
