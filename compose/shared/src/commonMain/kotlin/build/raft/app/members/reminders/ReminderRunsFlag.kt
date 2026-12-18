package build.raft.app.members.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import build.raft.app.data.REMINDER_RUNS_FEATURE_FLAG_KEY
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides

/**
 * Read-only evaluation of [REMINDER_RUNS_FEATURE_FLAG_KEY] for [serverId] plus local Diagnostics
 * override [registry]. Default OFF when unresolved or missing.
 */
internal fun resolveReminderRunsFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isReminderRunsEnabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(REMINDER_RUNS_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordReminderRunsFlagDecision(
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
    if (!registry.snapshot(REMINDER_RUNS_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isReminderRunsEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = REMINDER_RUNS_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [REMINDER_RUNS_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides
 * (ForceOn / ForceOff / Server), triggering zero extra network fetches.
 */
@Composable
internal fun rememberReminderRunsFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(REMINDER_RUNS_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordReminderRunsFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveReminderRunsFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}
