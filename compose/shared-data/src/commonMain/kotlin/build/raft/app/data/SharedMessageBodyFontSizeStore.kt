package build.raft.app.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import build.raft.app.RaftCoreInternalApi
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Single device-wide storage key for whole-app UI font size (`sm` / `md` / `lg`). Never synced to account. */
@RaftCoreInternalApi const val RaftAppFontSizeStorageKey = "settings:persist:app_font_size:v1"

/** Default whole-app UI font size tier (`md`, 1.0x multiplier — zero drift from system default). */
const val RaftAppFontSizeDefault: String = "md"

/** Whole-app `LocalDensity.fontScale` multipliers for Small / Medium / Large tiers. */
const val RaftAppFontScaleSmall: Float = 0.875f
const val RaftAppFontScaleMedium: Float = 1.0f
const val RaftAppFontScaleLarge: Float = 1.15f

/** Returns the whole-app `fontScale` multiplier for [tierKey] (`sm` / `md` / `lg`, defaulting to `1.0f`). */
fun raftAppFontScaleMultiplier(tierKey: String?): Float =
    when (normalizeSettingsMessageBodyFontSize(tierKey)) {
        "sm" -> RaftAppFontScaleSmall
        "lg" -> RaftAppFontScaleLarge
        else -> RaftAppFontScaleMedium
    }

data class SharedMessageBodyFontSizeState(
    val selectedKey: String = RaftAppFontSizeDefault,
    val selectedKeysByOwner: Map<String, String> = emptyMap(),
    val loadingOwners: Set<String> = emptySet(),
    val loadedOwners: Set<String> = emptySet(),
) {
    fun selectedKey(@Suppress("UNUSED_PARAMETER") ownerKey: String? = null): String = selectedKey
}

@RaftCoreInternalApi fun messageBodyFontSizeOwnerKey(environmentId: String, accountId: String): String? {
    val environment = environmentId.trim().trimEnd('/').takeIf { it.isNotBlank() } ?: return null
    val account = accountId.trim().takeIf { it.isNotBlank() } ?: return null
    return "$environment|$account"
}

/**
 * The owner key of the last committed auth session in [environmentId], read lock-free from the
 * session store ([KeyValueAuthSessionStore.readCommittedSessionSnapshot]). Null when signed out
 * or the store is not installed.
 */
@RaftCoreInternalApi fun messageBodyFontSizeCommittedOwnerKey(environmentId: String): String? {
    val accountId =
        runCatching {
            KeyValueAuthSessionStore(RaftSharedAuthSessionKeyValueStoreProvider.create().store)
                .readCommittedSessionSnapshot()
                ?.user
                ?.id
        }.getOrNull() ?: return null
    return messageBodyFontSizeOwnerKey(environmentId, accountId)
}

/**
 * A conversation page's owner key: its captured session's account ([accountId]), or before it has
 * one (the cached first frame) the committed session's ([messageBodyFontSizeCommittedOwnerKey]).
 */
@RaftCoreInternalApi fun threadMessageBodyOwnerKey(environmentId: String, accountId: String?): String? =
    accountId?.let { messageBodyFontSizeOwnerKey(environmentId, it) }
        ?: messageBodyFontSizeCommittedOwnerKey(environmentId)

/**
 * Legacy per-owner last-known copy of the message body font size (`sm` / `md` / `lg`), retained
 * solely for one-time upgrade migration into [AppFontSizeLocalStore]'s device-wide key
 * ([RaftAppFontSizeStorageKey]). New writes never sync with or read from the server.
 */
class MessageBodyFontSizeLastKnownStore(private val store: SharedPreferenceStore) {
    internal val preferenceStore: SharedPreferenceStore
        get() = store

    /** The owner whose size was written last (the account this device last used). */
    fun lastOwnerKey(): String? = store.getString(LAST_OWNER_KEY)?.takeIf { it.isNotBlank() }

    fun read(ownerKey: String): String? =
        store.getString(ownerStorageKey(ownerKey))?.let(::normalizeSettingsMessageBodyFontSize)

    fun write(ownerKey: String, selectedKey: String) {
        store.putString(ownerStorageKey(ownerKey), selectedKey)
        store.putString(LAST_OWNER_KEY, ownerKey)
    }

    private fun ownerStorageKey(ownerKey: String) = "$OWNER_KEY_PREFIX$ownerKey"

    private companion object {
        const val LAST_OWNER_KEY = "settings:persist:message_body_font_size:v1:last_owner"
        const val OWNER_KEY_PREFIX = "settings:persist:message_body_font_size:v1:owner:"
    }
}

/**
 * Strictly device-local storage for the whole-app UI font size tier (`sm` / `md` / `lg`).
 *
 * Uses one device-wide key ([RaftAppFontSizeStorageKey]) in [SharedPreferenceStore] and NEVER
 * syncs to or from the user's server account. On first read after an upgrade when the new key is
 * unset, seeds from the legacy [MessageBodyFontSizeLastKnownStore] last-owner value if present,
 * otherwise defaults to `"md"`.
 */
class AppFontSizeLocalStore(private val store: SharedPreferenceStore) {
    fun read(): String {
        val current = store.getString(RaftAppFontSizeStorageKey)?.takeIf { it.isNotBlank() }
        if (current != null) {
            return normalizeSettingsMessageBodyFontSize(current)
        }
        val legacyStore = MessageBodyFontSizeLastKnownStore(store)
        val migrated = legacyStore.lastOwnerKey()?.let(legacyStore::read)
        if (migrated != null) {
            store.putString(RaftAppFontSizeStorageKey, migrated)
            return migrated
        }
        return RaftAppFontSizeDefault
    }

    fun write(selectedKey: String): String {
        val normalized = normalizeSettingsMessageBodyFontSize(selectedKey)
        store.putString(RaftAppFontSizeStorageKey, normalized)
        return normalized
    }
}

/**
 * Snapshot-free, thread-safe backing store for [RaftAppFontSizeRuntime].
 *
 * Uses [MutableStateFlow] rather than Compose `mutableStateOf` so reads from background threads
 * never allocate Compose snapshot state records off the main thread (`check_source_constraints.py`),
 * while `@Composable observe*()` updates the root `LocalDensity.fontScale` immediately on change.
 */
@RaftCoreInternalApi class RaftAppFontSizeStore(
    private val defaultStoreProvider: () -> SharedPreferenceStore = ::raftSharedPreferenceStore,
) {
    private val lock = SynchronizedObject()

    @Volatile
    private var loaded = false

    @Volatile
    private var storeOverride: SharedPreferenceStore? = null

    private val selectedKeyFlow = MutableStateFlow(RaftAppFontSizeDefault)

    private fun store(): SharedPreferenceStore = storeOverride ?: defaultStoreProvider()

    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val prefStore = runCatching { store() }.getOrNull() ?: return
            selectedKeyFlow.value = runCatching { AppFontSizeLocalStore(prefStore).read() }.getOrDefault(RaftAppFontSizeDefault)
            loaded = true
        }
    }

    val selectedKey: String
        get() {
            ensureLoaded()
            return selectedKeyFlow.value
        }

    val fontScaleMultiplier: Float
        get() = raftAppFontScaleMultiplier(selectedKey)

    @Composable
    fun observeSelectedKey(): String {
        ensureLoaded()
        return selectedKeyFlow.collectAsState().value
    }

    @Composable
    fun observeFontScaleMultiplier(): Float = raftAppFontScaleMultiplier(observeSelectedKey())

    fun select(tierKey: String): String =
        synchronized(lock) {
            val normalized = normalizeSettingsMessageBodyFontSize(tierKey)
            loaded = true
            selectedKeyFlow.value = normalized
            runCatching { AppFontSizeLocalStore(store()).write(normalized) }
            normalized
        }

    /** Tests: a fresh store, read again on next access. */
    @RaftCoreInternalApi fun resetForTest(store: SharedPreferenceStore?) {
        synchronized(lock) {
            loaded = false
            storeOverride = store
            selectedKeyFlow.value = RaftAppFontSizeDefault
        }
    }
}

/**
 * Process-scoped device-local whole-app UI font size choice (`sm` / `md` / `lg`, defaulting to
 * `md`). Backed by [AppFontSizeLocalStore] with zero account/server sync.
 */
object RaftAppFontSizeRuntime {
    private val backing = RaftAppFontSizeStore()

    fun ensureLoaded() = backing.ensureLoaded()

    val selectedKey: String
        get() = backing.selectedKey

    val fontScaleMultiplier: Float
        get() = backing.fontScaleMultiplier

    @Composable
    fun observeSelectedKey(): String = backing.observeSelectedKey()

    @Composable
    fun observeFontScaleMultiplier(): Float = backing.observeFontScaleMultiplier()

    fun select(tierKey: String): String = backing.select(tierKey)

    /** Tests: a fresh store, read again on next access. */
    @RaftCoreInternalApi fun resetForTest(store: SharedPreferenceStore?) = backing.resetForTest(store)
}

/**
 * The [Density] instance produced by the enclosing [RaftProvideAppFontScale], or null if none has
 * run yet. Comparing this against [LocalDensity.current] makes [RaftProvideAppFontScale]:
 * - idempotent under nesting in the same window (`RaftCmpRoot` inside `RaftCmpToastLayer`,
 *   `RaftPagerHost` inside `RaftCmpRoot`, `RaftChildPage`, nested `RaftDesignSystemTheme`), so
 *   `fontScale` is NEVER multiplied twice; AND
 * - self-healing across Android `Dialog` / `Popup` windows whose `ProvideAndroidCompositionLocals`
 *   resets `LocalDensity` back to the unscaled `Resources` density while inheriting this local.
 */
@RaftCoreInternalApi val LocalRaftAppScaledDensity = staticCompositionLocalOf<Density?> { null }

/**
 * Applies the device-local app font scale multiplier to [LocalDensity.fontScale] (leaving
 * [Density.density] unchanged so dp spacing, icons, and touch targets stay crisp) at the app root
 * and across separate modal windows.
 *
 * Idempotent under nesting via [LocalRaftAppScaledDensity]. When the resolved multiplier is
 * [RaftAppFontScaleMedium] (`1.0f`), preserves the exact host [Density] instance for zero drift.
 */
@Composable
fun RaftProvideAppFontScale(
    multiplier: Float? = null,
    content: @Composable () -> Unit,
) {
    val currentDensity = LocalDensity.current
    val inheritedScaled = LocalRaftAppScaledDensity.current
    val alreadyApplied = inheritedScaled != null && inheritedScaled == currentDensity
    val resolvedMultiplier =
        if (alreadyApplied) {
            RaftAppFontScaleMedium
        } else {
            multiplier ?: RaftAppFontSizeRuntime.observeFontScaleMultiplier()
        }
    val effectiveDensity =
        if (alreadyApplied || resolvedMultiplier == RaftAppFontScaleMedium) {
            currentDensity
        } else {
            remember(currentDensity, resolvedMultiplier) {
                Density(
                    density = currentDensity.density,
                    fontScale = currentDensity.fontScale * resolvedMultiplier,
                )
            }
        }
    CompositionLocalProvider(
        LocalDensity provides effectiveDensity,
        LocalRaftAppScaledDensity provides effectiveDensity,
        content = content,
    )
}

/**
 * Process-scoped, strictly device-local store for the app's UI font size tier (`sm` / `md` / `lg`).
 *
 * Never loads from or writes to the server account: [ensureLoaded] and [acceptAuthoritative] are
 * strict no-ops so server responses (`GET /api/auth/me`) can never overwrite the local device
 * setting. Local changes go through [select] (or [RaftAppFontSizeRuntime.select]).
 */
class SharedMessageBodyFontSizeStore(
    @Suppress("UNUSED_PARAMETER") private val scope: CoroutineScope,
    private val diagnosticsLogger: (String) -> Unit = {},
    lastKnown: MessageBodyFontSizeLastKnownStore? = null,
    private val localStore: AppFontSizeLocalStore? = lastKnown?.let { AppFontSizeLocalStore(it.preferenceStore) },
) {
    private val lock = SynchronizedObject()
    private val _state = MutableStateFlow(initialState())

    private fun initialState(): SharedMessageBodyFontSizeState {
        val selected = runCatching { localStore?.read() }.getOrNull() ?: RaftAppFontSizeDefault
        return SharedMessageBodyFontSizeState(selectedKey = selected)
    }

    val state: StateFlow<SharedMessageBodyFontSizeState> = _state.asStateFlow()

    fun select(selectedKey: String): String =
        synchronized(lock) {
            val normalized = normalizeSettingsMessageBodyFontSize(selectedKey)
            runCatching { localStore?.write(normalized) }
            _state.value = SharedMessageBodyFontSizeState(selectedKey = normalized)
            diagnosticsLogger("app_font_size source=local selected=$normalized")
            normalized
        }

    /** No-op: font size is strictly device-local and never loaded from the server. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun ensureLoaded(
        ownerKey: String,
        force: Boolean = false,
        loadAppearance: suspend () -> DataResult<SettingsAppearanceSnapshot>,
    ) = Unit

    /** No-op: font size is strictly device-local and never overwritten by server snapshots. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun acceptAuthoritative(ownerKey: String, snapshot: SettingsAppearanceSnapshot) = Unit
}
