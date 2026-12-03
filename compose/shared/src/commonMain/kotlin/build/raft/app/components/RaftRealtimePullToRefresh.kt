package build.raft.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides

/**
 * Pull-to-refresh on a page that realtime already keeps current (#proj-mobile:#501).
 *
 * Each [RaftPullToRefresh] / [RaftStorePullToRefreshBox] call site on such a page (Home, Activity
 * and its To answer filter, Tasks, server and channel Members, an agent's Activity overview, Workers
 * and Worker timeline, Computers and a Computer's page) passes
 * `enabled = pageEnabled && rememberRaftRealtimePagePullToRefreshEnabled()`. Pages without realtime
 * (Saved, Feedback list and ticket, a channel's Files) do not ask and keep pulling.
 *
 * With [MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY] on for the session's current server (or
 * forced on by the local diagnostics override) this answers false: the box draws its content
 * unchanged with no gesture and no indicator, its nested-scroll connection consumes nothing, so the
 * list scrolls, flings and over-scrolls as a plain list, and no refresh is exposed to accessibility.
 * Off, unresolved, missing, or no session: true (pull-to-refresh as before).
 */
/**
 * Pull-to-refresh mode on a page that realtime already keeps current (#proj-mobile:#501, #512).
 *
 * When [MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY] is OFF (or unresolved), returns
 * [RaftPullToRefreshMode.Standard] whenever [pageEnabled] is true. When the flag is ON, returns
 * [RaftPullToRefreshMode.Silent]: rubber-band bounce is kept with no spinner, no threshold haptic,
 * and no hold gap, and releasing past the threshold runs the page's shared 10 s debounced silent
 * incremental sync.
 */
@Composable
internal fun rememberRaftRealtimePagePullToRefreshMode(pageEnabled: Boolean = true): RaftPullToRefreshMode {
    val standardEnabled = rememberRaftRealtimePagePullToRefreshEnabled()
    return when {
        !pageEnabled -> RaftPullToRefreshMode.Disabled
        standardEnabled -> RaftPullToRefreshMode.Standard
        else -> RaftPullToRefreshMode.Silent
    }
}

@Composable
internal fun rememberRaftRealtimePagePullToRefreshEnabled(): Boolean {
    LocalRaftRealtimePullToRefreshOff.current?.let { off -> return !off }
    val provider = RaftSharedStoreRegistry.currentOrNull() ?: return true
    val flags = provider.serverFeatureFlags
    val flagRevision by flags.snapshotRevision.collectAsState()
    val overrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY)
            .collectAsState()
    // A server switch or sign-in/out changes the scope the flag is read for.
    var sessionRevision by remember(provider) { mutableLongStateOf(0L) }
    LaunchedEffect(provider) {
        provider.authStore.sessionChanges.collect { sessionRevision += 1L }
    }
    return remember(provider, flagRevision, overrideRevision, sessionRevision) {
        !readRaftRealtimePullToRefreshOff(provider)
    }
}

/**
 * Pins the flag for a subtree (tests, previews, visual fixtures): non-null wins over the server
 * flag and the diagnostics override.
 */
internal val LocalRaftRealtimePullToRefreshOff = compositionLocalOf<Boolean?> { null }

private fun readRaftRealtimePullToRefreshOff(provider: RaftSharedStoreProvider): Boolean {
    val session = runCatching { provider.authStore.readCommittedSessionSnapshot() }.getOrNull()
    val serverId =
        session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.servers?.firstOrNull()?.id?.trim().orEmpty()
    val environmentId = runCatching { provider.apiEnvironmentStore.current().apiBaseUrl }.getOrDefault("")
    return resolveRaftRealtimePullToRefreshOff(
        serverFeatureFlags = provider.serverFeatureFlags,
        registry = ProcessDiagnosticFeatureFlagOverrides.registry,
        environmentId = environmentId,
        accountId = session?.user?.id?.trim().orEmpty(),
        serverId = serverId,
    )
}

/**
 * Whether pull-to-refresh is off on realtime pages: the server's evaluation of
 * [MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY] for [serverId] (false when unresolved or
 * there is no server), then the diagnostics override [registry] (ForceOn / ForceOff win).
 */
internal fun resolveRaftRealtimePullToRefreshOff(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
): Boolean {
    val normalizedServerId = serverId.trim()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isEnabled(ServerId(normalizedServerId), MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY) == true
    return registry.decide(
        key = MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY,
        serverEffective = serverEffective,
        scope =
            DiagnosticFeatureFlagScope(
                environmentId = environmentId.trim().trimEnd('/'),
                accountId = accountId,
                serverId = normalizedServerId,
            ),
    ).finalEffective
}

/** How a realtime page's pull-to-refresh behaves ([rememberRaftRealtimePagePullToRefreshMode]). */
internal enum class RaftPullToRefreshMode {
    /** Standard pull-to-refresh with spinner, threshold haptic, hold gap, and visible refresh. */
    Standard,

    /**
     * Realtime-page silent pull (#proj-mobile:#512): rubber-band overscroll bounce is kept,
     * with no spinner, no threshold haptic, and no hold gap; releasing past threshold invokes
     * [onSilentRefresh] (a 10 s debounced background incremental sync sharing `#500`'s entry).
     */
    Silent,

    /** Completely disabled (e.g. while initial loading skeleton is showing). */
    Disabled,
}

internal val RaftPullToRefreshMode.enabled: Boolean
    get() = this != RaftPullToRefreshMode.Disabled

internal val RaftPullToRefreshMode.silent: Boolean
    get() = this == RaftPullToRefreshMode.Silent
