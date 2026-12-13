package build.raft.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.SpanStyle
import build.raft.app.KmmResourceLocaleRuntime
import build.raft.app.RaftUiTextLocaleState
import build.raft.app.data.MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.getBoolean
import build.raft.app.data.putBoolean
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.format.RaftFormatLocale
import build.raft.app.isRaftMonoFamily
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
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
 *   stored on this device and off until someone turns it on ([RaftTextAutospacePreference]).
 * [RaftDesignSystemTheme] provides the result as [LocalRaftTextAutospace].
 *
 * The language: Chrome puts a gap between an ideograph and narrow punctuation (`,` `.` `:` `!` `%`
 * ...) only where the text's `lang` is Chinese, and the web sets `<html lang>` to its UI language
 * (zh-CN, zh-TW under a Chinese UI). The App follows its own UI language the same way.
 */

private val isRaftAppCode: (SpanStyle) -> Boolean = { isRaftMonoFamily(it.fontFamily) }

/** The app's auto spacing: its code face (Space Mono) keeps no gaps, as web code keeps `no-autospace`. */
internal val RaftAppTextAutospace = RaftTextAutospace(isCode = isRaftAppCode)

/** [RaftAppTextAutospace] under a Chinese UI: narrow punctuation beside an ideograph gets a gap too. */
internal val RaftAppTextAutospaceChinese = RaftTextAutospace(isCode = isRaftAppCode, chinese = true)

/** Auto spacing on only when the server flag is on and the Appearance switch is on. */
internal fun resolveRaftTextAutospace(flagOn: Boolean, settingOn: Boolean, chineseUi: Boolean = false): RaftTextAutospace? =
    when {
        !flagOn || !settingOn -> null
        chineseUi -> RaftAppTextAutospaceChinese
        else -> RaftAppTextAutospace
    }

/** Whether [locale], the App's UI language, is Chinese, as Blink's `IsMacrolanguageChinese` reads `lang`. */
internal fun isRaftChineseUi(locale: RaftFormatLocale): Boolean = locale.languageTag.substringBefore('-').equals("zh", ignoreCase = true)

/** The Appearance switch "Space between Chinese and English": this device, off by default (#proj-mobile:db46169c). */
internal object RaftTextAutospacePreference {
    const val KEY: String = "mobile:text_autospace:enabled"

    /** Set in this process ([setEnabled]): a flow, so every text follows a change at once. */
    private val changed = MutableStateFlow<Boolean?>(null)

    /** Read from storage once per process (plain cache). */
    private var stored: Boolean? = null

    /** The switch: a storage failure reads off (the default). */
    fun enabled(store: () -> SharedPreferenceStore = ::raftSharedPreferenceStore): Boolean =
        changed.value ?: stored ?: runCatching { store().getBoolean(KEY, false) }.getOrDefault(false).also { stored = it }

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
 * [registry] (ForceOn / ForceOff win while diagnostics are entitled).
 *
 * Read-only, so it is safe in composition: it never records a decision in [registry]. (Recording,
 * `registry.decide`, bumps the key's revision whenever the scope is incomplete, e.g. signed out;
 * a reader keyed on that revision would then recompose forever.)
 */
internal fun resolveRaftTextAutospaceFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String,
): Boolean {
    val normalizedServerId = serverId.trim()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isEnabled(ServerId(normalizedServerId), MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY) == true
    val snapshot = registry.snapshot(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY)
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
internal fun recordRaftTextAutospaceFlagDecision(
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
    if (!registry.snapshot(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isEnabled(ServerId(scope.serverId), MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY) == true
    registry.decide(key = MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/** [MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY] for the session's current server, recomputed when it can change. */
@Composable
internal fun rememberRaftTextAutospaceFlag(): Boolean {
    val provider = RaftSharedStoreRegistry.currentOrNull() ?: return false
    val flags = provider.serverFeatureFlags
    val flagRevision by flags.snapshotRevision.collectAsState()
    val overrideRevisions = remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    // A server switch or sign-in/out changes the server the flag is read for.
    var sessionRevision by remember(provider) { mutableLongStateOf(0L) }
    LaunchedEffect(provider) {
        provider.authStore.sessionChanges.collect { sessionRevision += 1L }
    }
    val scope = remember(provider, sessionRevision) { readRaftTextAutospaceScope(provider) }
    // The diagnostics page's evidence, off composition and only with a complete scope.
    LaunchedEffect(provider, scope, flagRevision) {
        recordRaftTextAutospaceFlagDecision(
            serverFeatureFlags = flags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            environmentId = scope.environmentId,
            accountId = scope.accountId,
            serverId = scope.serverId,
        )
    }
    return remember(provider, scope, flagRevision, overrideRevision) {
        resolveRaftTextAutospaceFlag(flags, ProcessDiagnosticFeatureFlagOverrides.registry, scope.serverId)
    }
}

private fun readRaftTextAutospaceScope(provider: RaftSharedStoreProvider): DiagnosticFeatureFlagScope {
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

/** What [RaftDesignSystemTheme] provides as [LocalRaftTextAutospace]. */
@Composable
internal fun rememberRaftAppTextAutospace(): RaftTextAutospace? {
    val flagOn = rememberRaftTextAutospaceFlag()
    // The UI language: the Language setting, or the device's (re-read on resume, which refreshes
    // RaftUiTextLocaleState) when it is System.
    val appLocale by KmmResourceLocaleRuntime.locale.collectAsState()
    val uiLocaleList = RaftUiTextLocaleState.localeList
    val chineseUi = remember(appLocale, uiLocaleList) { isRaftChineseUi(RaftFormatLocale.current()) }
    // The stored switch is read only while the flag is on: off, nothing is spaced whatever it says.
    return resolveRaftTextAutospace(flagOn, flagOn && RaftTextAutospacePreference.observeEnabled(), chineseUi)
}
