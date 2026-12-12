package build.raft.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.getBoolean
import build.raft.app.data.putBoolean
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.isRaftMonoFamily
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.designsystem.text.RaftTextAutospace
import kotlinx.coroutines.flow.MutableStateFlow

/*
 * CJK/Latin auto spacing in the app (#proj-mobile:#625; the drawing is the design system's,
 * RaftAutospace.kt). Two switches decide it, both needed:
 * - the server flag [MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY] for the session's current server
 *   (off when unresolved, missing, or without a session), then the diagnostics override;
 * - while the flag is on, the Settings > Appearance switch "Space between Chinese and English",
 *   stored on this device and on until someone turns it off ([RaftTextAutospacePreference]).
 * [RaftDesignSystemTheme] provides the result as [LocalRaftTextAutospace].
 */

/** The app's auto spacing: its code face (Space Mono) keeps no gaps, as web code keeps `no-autospace`. */
internal val RaftAppTextAutospace = RaftTextAutospace(isCode = { isRaftMonoFamily(it.fontFamily) })

/** Auto spacing on only when the server flag is on and the Appearance switch is on. */
internal fun resolveRaftTextAutospace(flagOn: Boolean, settingOn: Boolean): RaftTextAutospace? =
    if (flagOn && settingOn) RaftAppTextAutospace else null

/** The Appearance switch "Space between Chinese and English": this device, on by default. */
internal object RaftTextAutospacePreference {
    const val KEY: String = "mobile:text_autospace:enabled"

    /** Set in this process ([setEnabled]): a flow, so every text follows a change at once. */
    private val changed = MutableStateFlow<Boolean?>(null)

    /** Read from storage once per process (plain cache). */
    private var stored: Boolean? = null

    /** The switch: a storage failure reads on (the default). */
    fun enabled(store: () -> SharedPreferenceStore = ::raftSharedPreferenceStore): Boolean =
        changed.value ?: stored ?: runCatching { store().getBoolean(KEY, true) }.getOrDefault(true).also { stored = it }

    /** [enabled], recomposing when the switch changes. */
    @Composable
    fun observeEnabled(): Boolean {
        val set by changed.collectAsState()
        return set ?: enabled()
    }

    fun setEnabled(enabled: Boolean, store: () -> SharedPreferenceStore = ::raftSharedPreferenceStore) {
        runCatching { store().putBoolean(KEY, enabled) }
        changed.value = enabled
    }

    /** Tests: forget what was read and set, so the next [enabled] reads the store again. */
    internal fun resetForTest() {
        changed.value = null
        stored = null
    }
}

/**
 * Whether [MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY] is on: the server's evaluation for [serverId]
 * (false when unresolved, missing or there is no server), then the diagnostics override
 * [registry] (ForceOn / ForceOff win).
 */
internal fun resolveRaftTextAutospaceFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
): Boolean {
    val normalizedServerId = serverId.trim()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isEnabled(ServerId(normalizedServerId), MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY) == true
    return registry.decide(
        key = MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY,
        serverEffective = serverEffective,
        scope =
            DiagnosticFeatureFlagScope(
                environmentId = environmentId.trim().trimEnd('/'),
                accountId = accountId,
                serverId = normalizedServerId,
            ),
    ).finalEffective
}

/** [MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY] for the session's current server, recomputed when it can change. */
@Composable
internal fun rememberRaftTextAutospaceFlag(): Boolean {
    val provider = RaftSharedStoreRegistry.currentOrNull() ?: return false
    val flags = provider.serverFeatureFlags
    val flagRevision by flags.snapshotRevision.collectAsState()
    val overrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY)
            .collectAsState()
    // A server switch or sign-in/out changes the scope the flag is read for.
    var sessionRevision by remember(provider) { mutableLongStateOf(0L) }
    LaunchedEffect(provider) {
        provider.authStore.sessionChanges.collect { sessionRevision += 1L }
    }
    return remember(provider, flagRevision, overrideRevision, sessionRevision) {
        readRaftTextAutospaceFlag(provider)
    }
}

private fun readRaftTextAutospaceFlag(provider: RaftSharedStoreProvider): Boolean {
    val session = runCatching { provider.authStore.readCommittedSessionSnapshot() }.getOrNull()
    val serverId =
        session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.servers?.firstOrNull()?.id?.trim().orEmpty()
    val environmentId = runCatching { provider.apiEnvironmentStore.current().apiBaseUrl }.getOrDefault("")
    return resolveRaftTextAutospaceFlag(
        serverFeatureFlags = provider.serverFeatureFlags,
        registry = ProcessDiagnosticFeatureFlagOverrides.registry,
        environmentId = environmentId,
        accountId = session?.user?.id?.trim().orEmpty(),
        serverId = serverId,
    )
}

/** What [RaftDesignSystemTheme] provides as [LocalRaftTextAutospace]. */
@Composable
internal fun rememberRaftAppTextAutospace(): RaftTextAutospace? {
    val flagOn = rememberRaftTextAutospaceFlag()
    // The stored switch is read only while the flag is on: off, nothing is spaced whatever it says.
    return resolveRaftTextAutospace(flagOn, flagOn && RaftTextAutospacePreference.observeEnabled())
}
