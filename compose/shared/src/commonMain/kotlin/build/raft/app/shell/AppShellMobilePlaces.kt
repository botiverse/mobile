package build.raft.app.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import build.raft.app.RaftAppEntryRequest
import build.raft.app.RaftLucideIconName
import build.raft.app.appShellArtifactsShown
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftLastCountsPersistStorage
import build.raft.app.data.RaftMobileBarCountMax
import build.raft.app.data.RaftMobileBarCountMin
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftMobilePlacesSnapshot
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.RaftRailPlacesSnapshot
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedMobileRailPlacesState
import build.raft.app.data.SharedMobileRailPlacesStore
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedRailPlacesStore
import build.raft.app.data.SharedRailTabOrderIntent
import build.raft.app.data.SharedRailTabOrderStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.TAB_BAR_APPS_V0_FEATURE_FLAG_KEY
import build.raft.app.data.TAB_BAR_PLACES_V0_FEATURE_FLAG_KEY
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.isRaftMobileBuiltInPlaceId
import build.raft.app.data.raftRailAppPlaceClientId
import build.raft.app.data.raftRailPlacesWithVisibleReorder
import build.raft.app.data.raftRailTabOrderWithVisibleOrder
import build.raft.app.data.resolveAppLinkIconUrl
import build.raft.app.data.withRaftRailKeptPlaceKeys
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.model.ServerId
import build.raft.app.raftAppEntryOriginOf
import build.raft.app.raftPlatformIsAndroid
import build.raft.app.raftPlatformIsDesktop
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.LocalRaftPhoneTabRoot
import build.raft.app.settings.LocalRaftPhoneTabRootBottomInset
import build.raft.app.settings.LocalRaftPhoneTabRootWebViewBottomInset
import build.raft.app.settings.currentServerSummary
import build.raft.app.settings.iconName
import build.raft.app.settings.retainedAppShellSelectedTab
import build.raft.app.thread.dispatch
import build.raft.app.thread.key
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Minimum number of dynamic place tabs placed before the fixed Server tab on both Android and iOS (1 + 1 = 2). */
internal const val AppShellPhoneMinPlaceTabs: Int = 1

/** Default number of dynamic place tabs placed before the fixed Server tab on both Android and iOS (4 + 1 = 5). */
internal const val AppShellPhoneDefaultPlaceTabs: Int = 4

/** Maximum number of dynamic place tabs placed before the fixed Server tab on both Android and iOS (4 + 1 = 5). */
internal const val AppShellPhoneMaxPlaceTabs: Int = 4

/** Platform-resolved phone bottom-bar editable place tab cap (4 places + Server = 5 tabs on both Android and iOS). */
internal fun appShellPhoneMaxPlaceTabs(
    @Suppress("UNUSED_PARAMETER") isAndroid: Boolean = raftPlatformIsAndroid(),
): Int = AppShellPhoneMaxPlaceTabs

/** Lists every persisted phone tab-count scope written to [SharedPreferenceStore]. */
internal const val MOBILE_PHONE_TAB_COUNT_INDEX_KEY: String = "mobilePhoneTabCount:v1:index"

private const val MOBILE_PHONE_TAB_COUNT_VERSION: Int = 1
private const val MOBILE_PHONE_TAB_COUNT_MAX_SERVERS: Int = 64

internal fun mobilePhoneTabCountStorageKey(accountId: String, serverId: String): String =
    "mobilePhoneTabCount:v1:user:$accountId:server:$serverId"

internal fun encodeMobilePhoneTabCount(count: Int): String =
    buildJsonObject {
        put("v", MOBILE_PHONE_TAB_COUNT_VERSION)
        put("count", count)
    }.toString()

internal fun decodeMobilePhoneTabCount(raw: String?): Int? {
    if (raw.isNullOrBlank()) return null
    val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val version = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    if (version != MOBILE_PHONE_TAB_COUNT_VERSION) return null
    return (root["count"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
}

/**
 * Local per-account × per-server phone bottom-bar place tab count store:
 * both Android and iOS default to and cap at [AppShellPhoneMaxPlaceTabs] (4 places + Server = 5
 * tabs), while allowing shrinking down to [AppShellPhoneMinPlaceTabs] (1 place + Server = 2 tabs)
 * without auto-backfilling from the More grid. Legacy persisted counts above
 * [AppShellPhoneMaxPlaceTabs] (such as a previously stored 5 on Android) are safely clamped to
 * [AppShellPhoneMaxPlaceTabs] on read. Persisted locally per account × server without changing the
 * server's flat `mobilePlaces` wire contract.
 */
internal class MobilePhoneTabCountStore(
    preferenceStore: SharedPreferenceStore? = null,
    nowMillis: () -> Long = ::defaultNowMillis,
) {
    private val lock = SynchronizedObject()
    private val loadedScopes = HashSet<MobileRecentlyUsedScope>()
    private val storage: RaftLastCountsPersistStorage? =
        preferenceStore?.let { store ->
            RaftLastCountsPersistStorage(
                store = store,
                indexKey = MOBILE_PHONE_TAB_COUNT_INDEX_KEY,
                nowMillis = nowMillis,
                maxAgeMillis = Long.MAX_VALUE,
                maxServersPerUser = MOBILE_PHONE_TAB_COUNT_MAX_SERVERS,
            )
        }
    private val mutableState = MutableStateFlow<Map<MobileRecentlyUsedScope, Int>>(emptyMap())
    val state: StateFlow<Map<MobileRecentlyUsedScope, Int>> = mutableState.asStateFlow()

    fun tabCount(
        accountId: String?,
        serverId: String?,
        defaultCount: Int = AppShellPhoneDefaultPlaceTabs,
        maxCount: Int = appShellPhoneMaxPlaceTabs(),
    ): Int {
        val clampedMax = maxCount.coerceAtLeast(AppShellPhoneMinPlaceTabs)
        val clampedDefault = defaultCount.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
        val scope = scopeOrNull(accountId, serverId) ?: return clampedDefault
        val stored = synchronized(lock) { ensureLoadedLocked(scope) }
        return stored?.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax) ?: clampedDefault
    }

    fun setTabCount(
        accountId: String?,
        serverId: String?,
        count: Int,
        defaultCount: Int = AppShellPhoneDefaultPlaceTabs,
        maxCount: Int = appShellPhoneMaxPlaceTabs(),
    ) {
        val clampedMax = maxCount.coerceAtLeast(AppShellPhoneMinPlaceTabs)
        val clampedDefault = defaultCount.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
        val clamped = count.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
        val scope = scopeOrNull(accountId, serverId) ?: return
        synchronized(lock) {
            loadedScopes += scope
            if (clamped == clampedDefault) {
                val current = mutableState.value
                if (scope in current) mutableState.value = current - scope
                storage?.let { store ->
                    runCatching { store.remove(mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId)) }
                }
            } else {
                mutableState.value = mutableState.value + (scope to clamped)
                storage?.let { store ->
                    runCatching {
                        store.write(
                            mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId),
                            encodeMobilePhoneTabCount(clamped),
                        )
                    }
                }
            }
        }
    }

    fun resetServer(accountId: String?, serverId: String?) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        synchronized(lock) {
            loadedScopes += scope
            val current = mutableState.value
            if (scope in current) mutableState.value = current - scope
            storage?.let { store ->
                runCatching { store.remove(mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId)) }
            }
        }
    }

    fun dropServer(serverId: String, accountId: String?) {
        val normalizedServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val normalizedAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            loadedScopes.removeAll { scope ->
                scope.serverId == normalizedServer && (normalizedAccount == null || scope.accountId == normalizedAccount)
            }
            mutableState.value =
                mutableState.value.filterKeys { scope ->
                    !(scope.serverId == normalizedServer && (normalizedAccount == null || scope.accountId == normalizedAccount))
                }
            storage?.let { store ->
                runCatching { store.dropServer(normalizedServer, normalizedAccount) }
            }
        }
    }

    fun clearMemory() {
        synchronized(lock) {
            loadedScopes.clear()
            mutableState.value = emptyMap()
        }
    }

    private fun ensureLoadedLocked(scope: MobileRecentlyUsedScope): Int? {
        if (scope in loadedScopes) return mutableState.value[scope]
        loadedScopes += scope
        val store = storage ?: return mutableState.value[scope]
        val decoded =
            runCatching {
                decodeMobilePhoneTabCount(store.read(mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId)))
            }.getOrNull()
        if (decoded != null) {
            mutableState.value = mutableState.value + (scope to decoded)
        }
        return decoded
    }

    private fun scopeOrNull(accountId: String?, serverId: String?): MobileRecentlyUsedScope? {
        val normalizedAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalizedServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return MobileRecentlyUsedScope(accountId = normalizedAccount, serverId = normalizedServer)
    }
}

/**
 * Resolves the effective phone bottom-bar place tab count (`1..4`, matching
 * [AppShellPhoneMaxPlaceTabs] and `slock#17449`'s `mobileBarCount`) from server-backed
 * [serverBarCount] (`1..4`, or `null` when never saved on server) and local [localTabCount]
 * ([MobilePhoneTabCountStore]):
 * - When [serverBarCount] is valid (`1..4`): server is always authoritative, clamped to
 *   `1..clampedMax`.
 * - When [serverBarCount] is null or invalid: falls back to [localTabCount], clamped to
 *   `1..clampedMax` (default 4).
 */
internal fun resolveEffectiveMobilePhoneTabCount(
    serverBarCount: Int?,
    localTabCount: Int,
    maxCount: Int = AppShellPhoneMaxPlaceTabs,
): Int {
    val clampedMax = maxCount.coerceIn(AppShellPhoneMinPlaceTabs, AppShellPhoneMaxPlaceTabs)
    val wire = serverBarCount?.takeIf { it in RaftMobileBarCountMin..RaftMobileBarCountMax }
    return (wire ?: localTabCount).coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
}

/**
 * Mirrors an authoritative server-confirmed `mobileBarCount` (`1..4` or explicit `null` on
 * `slock#17449+` servers) into the local [MobilePhoneTabCountStore] cache so cold-start / offline
 * renders immediately match cross-device edits:
 * - Pre-`#17449` server (`serverSupportsBarCount == false`, `"mobileBarCount"` omitted from wire
 *   JSON): no-op — never touches the local per-server tab count.
 * - Server-confirmed `1..4`: writes [serverBarCount] (clamped `1..clampedMax`) into local cache.
 * - Server-confirmed `null` after a previously server-confirmed non-null count (reset on another
 *   device): resets local cache back to default `4`.
 * - Server-confirmed `null` when never previously confirmed non-null: preserves pre-migration
 *   local count until saved or reset.
 */
internal fun syncLocalMobilePhoneTabCountFromServer(
    tabCountStore: MobilePhoneTabCountStore,
    accountId: String?,
    serverId: String?,
    serverBarCount: Int?,
    previousServerBarCount: Int?,
    serverSupportsBarCount: Boolean = true,
    maxCount: Int = AppShellPhoneMaxPlaceTabs,
) {
    if (!serverSupportsBarCount) return
    if (accountId.isNullOrBlank() || serverId.isNullOrBlank()) return
    val clampedMax = maxCount.coerceIn(AppShellPhoneMinPlaceTabs, AppShellPhoneMaxPlaceTabs)
    val wire = serverBarCount?.takeIf { it in RaftMobileBarCountMin..RaftMobileBarCountMax }
    if (wire != null) {
        tabCountStore.setTabCount(
            accountId = accountId,
            serverId = serverId,
            count = wire.coerceAtMost(clampedMax),
            maxCount = clampedMax,
        )
    } else if (previousServerBarCount != null) {
        tabCountStore.resetServer(accountId, serverId)
    }
}

/**
 * Reconciles a [RaftMobilePlacesSnapshot] into [tabCountStore] and returns the next tracked
 * server-confirmed bar count (`previousConfirmedServerBarCount`):
 * - Pre-`#17449` server (`!snapshot.serverSupportsMobileBarCount`): clears tracking to `null` and
 *   leaves [tabCountStore] untouched so local tab-count edits never snap back when the server omits
 *   `"mobileBarCount"`.
 * - Optimistic write in flight (`snapshot.mobileBarCount != snapshot.confirmedMobileBarCount`):
 *   defers mirroring and keeps [previousConfirmedServerBarCount] untouched until the server
 *   confirms or rolls back.
 * - Confirmed `#17449+` state: mirrors [RaftMobilePlacesSnapshot.confirmedMobileBarCount] via
 *   [syncLocalMobilePhoneTabCountFromServer] and returns the new confirmed count.
 */
internal fun reconcileLocalMobilePhoneTabCountFromSnapshot(
    tabCountStore: MobilePhoneTabCountStore,
    accountId: String?,
    serverId: String?,
    snapshot: RaftMobilePlacesSnapshot?,
    previousConfirmedServerBarCount: Int?,
    maxCount: Int = AppShellPhoneMaxPlaceTabs,
): Int? {
    if (snapshot == null) return previousConfirmedServerBarCount
    if (!snapshot.serverSupportsMobileBarCount) return null
    if (snapshot.mobileBarCount != snapshot.confirmedMobileBarCount) return previousConfirmedServerBarCount
    syncLocalMobilePhoneTabCountFromServer(
        tabCountStore = tabCountStore,
        accountId = accountId,
        serverId = serverId,
        serverBarCount = snapshot.confirmedMobileBarCount,
        previousServerBarCount = previousConfirmedServerBarCount,
        serverSupportsBarCount = true,
        maxCount = maxCount,
    )
    return snapshot.confirmedMobileBarCount
}

/** Number of columns in the phone Server popover's overflow places grid (4-column grid; Settings lives in action rows). */
internal const val AppShellPhoneMoreGridColumns: Int = 4

/**
 * Whether per-server phone & native tablet/foldable navigation places are enabled for [serverId]
 * (`tab_bar_places_v0`, `#proj-mobile:#329`).
 *
 * - Default OFF when unresolved, missing, failed, or false.
 * - ALWAYS false on Desktop Compose (`isDesktop == true`), which exclusively uses desktop
 *   `rail_places_v0` / `places` and never reads `mobilePlaces`.
 */
internal fun appShellTabBarPlacesEnabled(
    flags: SharedServerFeatureFlags,
    serverId: String?,
    isDesktop: Boolean = raftPlatformIsDesktop(),
): Boolean {
    if (isDesktop) return false
    val id = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return flags.isEnabled(ServerId(id), TAB_BAR_PLACES_V0_FEATURE_FLAG_KEY)
}

/**
 * Whether third-party Apps in mobile navigation places are enabled for [serverId]
 * (`tab_bar_apps_v0`, `#proj-mobile:#455`).
 *
 * - Two-flag gate: effective ONLY when `tab_bar_places_v0` is ALSO enabled on [serverId].
 * - ALWAYS false on Desktop Compose (`isDesktop == true`).
 */
internal fun appShellTabBarAppsEnabled(
    flags: SharedServerFeatureFlags,
    serverId: String?,
    isDesktop: Boolean = raftPlatformIsDesktop(),
): Boolean {
    if (!appShellTabBarPlacesEnabled(flags, serverId, isDesktop = isDesktop)) return false
    val id = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return flags.isEnabled(ServerId(id), TAB_BAR_APPS_V0_FEATURE_FLAG_KEY)
}

/**
 * Maps a wire mobile place key (`RAIL_MOBILE_PLACE_IDS` or `app:<clientId>`) to its phone shell
 * tab key; null for desktop-only/unknown keys.
 */
internal fun raftShellTabKeyForMobilePlace(placeKey: String): String? =
    when (placeKey) {
        "chat" -> RaftAppDestination.Chat.id
        "activity" -> RaftAppDestination.Activity.id
        "tasks" -> RaftAppDestination.Tasks.id
        "search" -> AppShellSearchTabKey
        "artifacts" -> RaftAppDestination.Artifacts.id
        "members" -> RaftAppDestination.Members.id
        "computers" -> RaftAppDestination.Computers.id
        "apps" -> RaftAppDestination.Apps.id
        else -> raftRailAppPlaceClientId(placeKey)?.let { "$RaftRailAppPlacePrefix$it" }
    }

/** Maps a shell tab key or wide-rail item key back to its wire mobile place key (built-in or canonical `app:<clientId>`). */
internal fun raftMobilePlaceKeyForShellTab(shellTabKey: String): String? =
    when (shellTabKey) {
        RaftAppDestination.Chat.id -> "chat"
        RaftAppDestination.Activity.id -> "activity"
        RaftAppDestination.Tasks.id -> "tasks"
        AppShellSearchTabKey, AppShellRailSearchKey -> "search"
        RaftAppDestination.Artifacts.id, AppShellRailArtifactsKey -> "artifacts"
        RaftAppDestination.Members.id -> "members"
        RaftAppDestination.Computers.id, AppShellRailComputersKey -> "computers"
        RaftAppDestination.Apps.id, AppShellRailAppsKey -> "apps"
        else -> raftRailAppPlaceClientId(shellTabKey)?.let { "$RaftRailAppPlacePrefix$it" }
    }

/** Maps a wire mobile place key (`RAIL_MOBILE_PLACE_IDS` or `app:<clientId>`) to its native tablet/foldable rail item key. */
internal fun raftRailItemKeyForMobilePlace(placeKey: String): String? =
    when (placeKey) {
        "search" -> AppShellRailSearchKey
        else -> raftShellTabKeyForMobilePlace(placeKey)
    }

/**
 * Visibility rules for built-in mobile places (Kirby v8 #415 §7):
 * - `chat`, `activity`, `tasks`, `search`: always visible.
 * - `artifacts`: visible only when `workspace_artifacts_v0` is enabled for the server.
 * - `members`, `computers`, `apps`: hidden for guests (`isGuest == true`).
 */
internal fun appShellIsMobileBuiltInPlaceVisible(
    placeId: String,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
): Boolean =
    when (placeId) {
        "chat", "activity", "tasks", "search" -> true
        "artifacts" -> artifactsEnabled
        "members", "computers", "apps" -> !isGuest
        else -> false
    }

/**
 * Visible mobile places in server display order:
 * - Built-ins filtered by [artifactsEnabled] and [isGuest].
 * - When [appsEnabled] is true (`tab_bar_places_v0 && tab_bar_apps_v0`) and `!isGuest`, includes
 *   usable `RaftRailPlace.App` entries (`app:<clientId>`) in server order.
 * - When [appsEnabled] is false (or for guests), skips `app:` entries (Step 1 parity).
 * - Falls back to visible [RaftMobileBuiltInPlaceIds] when [mobilePlaces] is null or yields no
 *   visible places.
 */
internal fun appShellVisibleMobilePlaces(
    mobilePlaces: List<RaftRailPlace>?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    appsEnabled: Boolean = false,
): List<RaftRailPlace> {
    val visible =
        mobilePlaces
            ?.asSequence()
            ?.mapNotNull { place ->
                when {
                    place.isBuiltIn && isRaftMobileBuiltInPlaceId(place.key) ->
                        place.takeIf {
                            appShellIsMobileBuiltInPlaceVisible(
                                it.key,
                                artifactsEnabled = artifactsEnabled,
                                isGuest = isGuest,
                            )
                        }
                    appsEnabled && !isGuest && place.isApp -> {
                        val clientId = raftRailAppPlaceClientId(place.key) ?: return@mapNotNull null
                        val app = place.app ?: return@mapNotNull null
                        RaftRailPlace.app(app.copy(clientId = clientId))
                    }
                    else -> null
                }
            }
            ?.distinctBy { it.key }
            ?.toList()
            .orEmpty()
    if (visible.isNotEmpty()) return visible
    return RaftMobileBuiltInPlaceIds
        .filter { appShellIsMobileBuiltInPlaceVisible(it, artifactsEnabled = artifactsEnabled, isGuest = isGuest) }
        .map(RaftRailPlace::builtIn)
}

/**
 * Visible built-in mobile place IDs in display order for Step 1 (`tab_bar_places_v0`):
 * skips `app:` entries, filters by [artifactsEnabled] and [isGuest], falls back to
 * [RaftMobileBuiltInPlaceIds] when [mobilePlaces] is null or contains zero visible built-ins.
 */
internal fun appShellVisibleMobileBuiltInPlaceIds(
    mobilePlaces: List<RaftRailPlace>?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
): List<String> =
    appShellVisibleMobilePlaces(
        mobilePlaces = mobilePlaces,
        artifactsEnabled = artifactsEnabled,
        isGuest = isGuest,
        appsEnabled = false,
    ).map { it.key }

/** Indexes usable installed App places by canonical `app:<lowercase-clientId>` key. */
internal fun buildMobileAppPlacesByKey(
    mobilePlaces: List<RaftRailPlace>?,
    placeableApps: List<RaftRailPlaceApp> = emptyList(),
): Map<String, RaftRailPlaceApp> {
    val byKey = linkedMapOf<String, RaftRailPlaceApp>()
    placeableApps.forEach { app ->
        val normalizedId = app.clientId.lowercase()
        byKey["$RaftRailAppPlacePrefix$normalizedId"] = app.copy(clientId = normalizedId)
    }
    mobilePlaces?.forEach { place ->
        if (place.isApp) {
            val clientId = raftRailAppPlaceClientId(place.key) ?: return@forEach
            val app = place.app ?: return@forEach
            byKey["$RaftRailAppPlacePrefix$clientId"] = app.copy(clientId = clientId)
        }
    }
    return byKey
}

/**
 * Dynamic phone bottom-bar tab keys:
 * - Flag OFF: fixed [AppShellPhoneBottomBarKeys] (`home`, `activity`, `tasks`, `search`, `more`).
 * - Flag ON (`appsEnabled = false`): first `1..maxPlaceTabs` visible built-in places from
 *   [mobilePlaces] + fixed [AppShellServerTabKey] (`more`).
 * - Flag ON (`appsEnabled = true`): first `1..maxPlaceTabs` visible places (built-ins and usable
 *   `app:<clientId>` Apps) from [mobilePlaces] + fixed [AppShellServerTabKey] (`more`).
 */
internal fun appShellDynamicPhoneTabKeys(
    enabled: Boolean,
    mobilePlaces: List<RaftRailPlace>?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    maxPlaceTabs: Int = AppShellPhoneMaxPlaceTabs,
    appsEnabled: Boolean = false,
): List<String> {
    if (!enabled) return AppShellPhoneBottomBarKeys
    val placeTabs =
        appShellVisibleMobilePlaces(
            mobilePlaces = mobilePlaces,
            artifactsEnabled = artifactsEnabled,
            isGuest = isGuest,
            appsEnabled = appsEnabled,
        )
            .mapNotNull { place -> raftShellTabKeyForMobilePlace(place.key) }
            .take(maxPlaceTabs.coerceIn(AppShellPhoneMinPlaceTabs, AppShellPhoneMaxPlaceTabs))
            .ifEmpty { listOf(RaftAppDestination.Chat.id) }
    return placeTabs + AppShellServerTabKey
}

/**
 * First (primary) top-level destination on the phone bottom bar: `"home"` when flag is OFF or
 * default order is active, otherwise the first place tab in [phoneTabKeys] (skipping `more`),
 * including an `app:<clientId>` tab when `tab_bar_apps_v0` is ON.
 */
internal fun appShellPhonePrimaryTabKey(phoneTabKeys: List<String> = AppShellPhoneBottomBarKeys): String =
    phoneTabKeys.firstOrNull { it != AppShellServerTabKey }
        ?: RaftAppDestination.Chat.id

/**
 * Whether [AppShellMobileRailPlacesEffects] should apply the server's 1st phone tab as the initial
 * landing destination:
 * - Only once per account session ([appliedDefaultServerId] == null) after the first mobile-places
 *   snapshot loads, never overriding the active tab when switching servers in place (D1a: switching
 *   servers from Activity/Tasks/etc. keeps the tab you are on unless unavailable on the new server).
 * - Never overrides an explicit launch tab ([hasExplicitInitialTab]) or a tab the user already
 *   chose or carried into [serverId] ([userPickedTabServerId] == [serverId]).
 */
internal fun appShellShouldApplyPhonePrimaryTabDefault(
    activeSnapshotLoaded: Boolean,
    appliedDefaultServerId: String?,
    serverId: String,
    hasExplicitInitialTab: Boolean,
    userPickedTabServerId: String?,
): Boolean =
    activeSnapshotLoaded &&
        appliedDefaultServerId == null &&
        !hasExplicitInitialTab &&
        userPickedTabServerId != serverId

/**
 * When a foldable/tablet widens into [navRailActive] while a promoted phone page tab (`artifacts`,
 * `computers`, `apps`) is selected, returns its inline rail destination key so the rail highlights
 * and renders it seamlessly.
 */
internal fun appShellPromotedPhoneTabMovesToRailInline(
    selectedTab: String,
    navRailActive: Boolean,
): String? {
    if (!navRailActive) return null
    return when (retainedAppShellSelectedTab(selectedTab)) {
        RaftAppDestination.Artifacts.id -> AppShellRailArtifactsKey
        RaftAppDestination.Computers.id -> AppShellRailComputersKey
        RaftAppDestination.Apps.id -> AppShellRailAppsKey
        else -> null
    }
}

/** Maps a built-in mobile place id (`RAIL_MOBILE_PLACE_IDS`) to its [RaftServerMenuEntry]. */
internal fun raftServerMenuEntryForMobilePlace(placeId: String): RaftServerMenuEntry? =
    when (placeId) {
        "chat" -> RaftServerMenuEntry.Home
        "activity" -> RaftServerMenuEntry.Activity
        "tasks" -> RaftServerMenuEntry.Tasks
        "search" -> RaftServerMenuEntry.Search
        "artifacts" -> RaftServerMenuEntry.Artifacts
        "members" -> RaftServerMenuEntry.Members
        "computers" -> RaftServerMenuEntry.Computers
        "apps" -> RaftServerMenuEntry.Apps
        else -> null
    }

/** One destination tile in the phone Server Tab Popover's overflow places grid (`tab_bar_places_v0`). */
internal sealed interface RaftMobilePopoverPlaceItem {
    val placeKey: String

    data class BuiltIn(
        override val placeKey: String,
        val entry: RaftServerMenuEntry,
    ) : RaftMobilePopoverPlaceItem

    data class App(
        override val placeKey: String,
        val app: RaftRailPlaceApp,
    ) : RaftMobilePopoverPlaceItem
}

/**
 * Server popover overflow places grid items when `tab_bar_places_v0` is ON:
 * - On wide layouts (`wide == true`), returns empty.
 * - On phones, lists ONLY the visible places NOT currently on [phoneTabKeys], in exact
 *   [mobilePlaces] order.
 * - When [appsEnabled] is false (or for guests), skips `app:` entries (Step 1 parity).
 * - When [appsEnabled] is true (`tab_bar_places_v0 && tab_bar_apps_v0`) and `!guest`, includes
 *   usable installed App places (`app:<clientId>`) interleaved in server order.
 * - Settings lives in the popover action rows above the grid, never inside the places grid.
 */
internal fun appShellMobileServerPopoverPlaces(
    mobilePlaces: List<RaftRailPlace>?,
    phoneTabKeys: List<String>,
    wide: Boolean,
    guest: Boolean,
    artifacts: Boolean,
    appsEnabled: Boolean = false,
): List<RaftMobilePopoverPlaceItem> {
    if (wide) return emptyList()
    val onBarPlaceKeys = phoneTabKeys.mapNotNull(::raftMobilePlaceKeyForShellTab).toSet()
    return appShellVisibleMobilePlaces(
        mobilePlaces = mobilePlaces,
        artifactsEnabled = artifacts,
        isGuest = guest,
        appsEnabled = appsEnabled,
    )
        .filter { it.key !in onBarPlaceKeys }
        .mapNotNull { place ->
            when {
                place.isBuiltIn ->
                    raftServerMenuEntryForMobilePlace(place.key)?.let { entry ->
                        RaftMobilePopoverPlaceItem.BuiltIn(placeKey = place.key, entry = entry)
                    }
                place.isApp ->
                    place.app?.let { app ->
                        RaftMobilePopoverPlaceItem.App(placeKey = place.key, app = app)
                    }
                else -> null
            }
        }
}

/**
 * Server popover destination grid entries when `tab_bar_places_v0` is ON (Kirby v9 #415):
 * - On wide layouts (`wide == true`), returns empty (matches existing rail rule).
 * - On phones, lists ONLY the visible built-in places NOT currently on [phoneTabKeys] (in
 *   [mobilePlaces] order — including `Home`, `Activity`, `Tasks`, `Search` if moved off the bar).
 *   `Settings` lives in the popover's action rows above the grid, never inside the places grid.
 */
internal fun appShellMobileServerMenuEntries(
    mobilePlaces: List<RaftRailPlace>?,
    phoneTabKeys: List<String>,
    wide: Boolean,
    guest: Boolean,
    artifacts: Boolean,
): List<RaftServerMenuEntry> =
    appShellMobileServerPopoverPlaces(
        mobilePlaces = mobilePlaces,
        phoneTabKeys = phoneTabKeys,
        wide = wide,
        guest = guest,
        artifacts = artifacts,
        appsEnabled = false,
    ).mapNotNull { (it as? RaftMobilePopoverPlaceItem.BuiltIn)?.entry }

/**
 * Projects the native Android / iOS tablet & foldable navigation rail items from `mobilePlaces`
 * when `tab_bar_places_v0` is ON (xxchan v6):
 * - When [appsEnabled] is false: built-in places only (skips `app:` entries).
 * - When [appsEnabled] is true (and `!isGuest`): includes usable installed App places with their
 *   icon and zero unread badge/dot.
 * - Preserves `mobilePlaces` order, including `search` ([AppShellRailSearchKey]) in its exact
 *   `mobilePlaces` slot so folding/unfolding keeps positions 1..4 consistent.
 * - Filters hidden built-ins (`artifacts` behind flag; `members`/`computers`/`apps` hidden for guests).
 * - NEVER called on Desktop Compose (`raftPlatformIsDesktop() == true`).
 */
internal fun projectNativeTabletRailItemsFromMobilePlaces(
    builtInItems: List<RaftBottomTabItemPayload>,
    searchItem: RaftBottomTabItemPayload,
    mobilePlaces: List<RaftRailPlace>?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    appsEnabled: Boolean = false,
    resolveIconUrl: (String?) -> String? = { it },
): List<RaftBottomTabItemPayload> {
    val itemsByPlaceId = linkedMapOf<String, RaftBottomTabItemPayload>()
    itemsByPlaceId["search"] = searchItem
    builtInItems.forEach { item ->
        val placeId = raftMobilePlaceKeyForShellTab(item.key) ?: return@forEach
        if (placeId != "search") {
            itemsByPlaceId[placeId] = item
        }
    }
    return appShellVisibleMobilePlaces(
        mobilePlaces = mobilePlaces,
        artifactsEnabled = artifactsEnabled,
        isGuest = isGuest,
        appsEnabled = appsEnabled,
    ).mapNotNull { place ->
        when {
            place.isBuiltIn -> itemsByPlaceId[place.key]
            place.isApp -> {
                val app = place.app ?: return@mapNotNull null
                RaftBottomTabItemPayload(
                    key = place.key,
                    label = app.name,
                    iconName = RaftLucideIconName.Blocks,
                    selected = false,
                    enabled = true,
                    badgeCount = 0,
                    attentionDot = false,
                    nativeBadgeCount = 0,
                    isAppPlace = true,
                    avatarSource = resolveIconUrl(app.iconUrl),
                    avatarFallbackLabel = app.name,
                )
            }
            else -> null
        }
    }
}

/**
 * Hosts a promoted phone bottom-bar destination (`Artifacts`, `Computers`, `Apps`) directly as a
 * top-level shell tab without a Back button while keeping phone top safe area, compact layout, and
 * bottom tab-bar clearance. Extracted outside `RaftAppShellReadyContent` to preserve its JVM method
 * size budget.
 */
@Composable
internal fun AppShellPromotedPhoneTabHost(
    page: Pair<String, JSONObject>?,
    bottomInset: Dp,
    webViewBottomInset: Dp,
    active: Boolean,
) {
    if (page == null) return
    CompositionLocalProvider(
        LocalRaftPhoneTabRoot provides true,
        LocalRaftPhoneTabRootBottomInset provides bottomInset,
        LocalRaftPhoneTabRootWebViewBottomInset provides webViewBottomInset,
    ) {
        RaftChildPage(
            pageName = page.first,
            pageData = page.second,
            modifier = Modifier.fillMaxSize(),
            active = active,
        )
    }
}

/** Consolidated per-server mobile places shell state, kept outside `RaftAppShellReadyContent`. */
internal data class AppShellMobilePlacesShellState(
    val isDesktopHost: Boolean,
    val enabled: Boolean,
    val appsEnabled: Boolean = false,
    val store: SharedMobileRailPlacesStore,
    val storeState: State<SharedMobileRailPlacesState>,
    val activeSnapshot: RaftMobilePlacesSnapshot?,
    val isGuest: Boolean,
    val artifactsEnabled: Boolean,
    val activePhoneTabKeys: List<String>,
    val placeTabCount: Int = AppShellPhoneDefaultPlaceTabs,
    val appPlacesByKey: Map<String, RaftRailPlaceApp> = emptyMap(),
    val resolveAppIconUrl: (String?) -> String? = { it },
)

@Composable
internal fun rememberAppShellMobilePlacesShellState(
    sharedStores: RaftSharedStoreProvider,
    readySession: StoredAuthSession?,
    readyServerId: String?,
    homeState: SharedHomeState,
    flagRevision: Long,
): AppShellMobilePlacesShellState {
    val isDesktopHost = remember { raftPlatformIsDesktop() }
    val enabled =
        remember(sharedStores.serverFeatureFlags, readyServerId, flagRevision, isDesktopHost) {
            appShellTabBarPlacesEnabled(sharedStores.serverFeatureFlags, readyServerId, isDesktop = isDesktopHost)
        }
    val appsEnabled =
        remember(sharedStores.serverFeatureFlags, readyServerId, flagRevision, isDesktopHost) {
            appShellTabBarAppsEnabled(sharedStores.serverFeatureFlags, readyServerId, isDesktop = isDesktopHost)
        }
    val store = sharedStores.mobileRailPlacesStore
    val storeState = store.state.collectAsState()
    val stateValue by storeState
    val tabCountMap by sharedStores.mobilePhoneTabCountStore.state.collectAsState()
    val accountId = readySession?.user?.id
    val localPlaceTabCount =
        remember(tabCountMap, accountId, readyServerId) {
            sharedStores.mobilePhoneTabCountStore.tabCount(
                accountId = accountId,
                serverId = readyServerId,
                defaultCount = AppShellPhoneDefaultPlaceTabs,
                maxCount = AppShellPhoneMaxPlaceTabs,
            )
        }
    val activeSnapshot = if (enabled) stateValue.activeSnapshot else null
    val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
    val serverSupportsBarCount = supportedSnapshot != null
    val serverBarCount = supportedSnapshot?.mobileBarCount
    val confirmedServerBarCount = supportedSnapshot?.confirmedMobileBarCount
    var previousConfirmedServerBarCount by remember(accountId, readyServerId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(
        enabled,
        accountId,
        readyServerId,
        activeSnapshot != null,
        serverSupportsBarCount,
        confirmedServerBarCount,
        serverBarCount,
    ) {
        if (!enabled || activeSnapshot == null) return@LaunchedEffect
        previousConfirmedServerBarCount =
            reconcileLocalMobilePhoneTabCountFromSnapshot(
                tabCountStore = sharedStores.mobilePhoneTabCountStore,
                accountId = accountId,
                serverId = readyServerId,
                snapshot = activeSnapshot,
                previousConfirmedServerBarCount = previousConfirmedServerBarCount,
                maxCount = AppShellPhoneMaxPlaceTabs,
            )
    }
    val placeTabCount =
        remember(serverBarCount, localPlaceTabCount) {
            resolveEffectiveMobilePhoneTabCount(
                serverBarCount = serverBarCount,
                localTabCount = localPlaceTabCount,
                maxCount = AppShellPhoneMaxPlaceTabs,
            )
        }
    val role =
        (homeState.content as? SharedHomeContentState.Content)
            ?.takeIf { it.snapshot.server.id.value == readyServerId }
            ?.snapshot?.server?.role
            ?: readySession?.servers?.firstOrNull { it.id == readyServerId }?.role
            ?: readySession?.currentServerSummary()?.role
    val isGuest = role.equals("guest", ignoreCase = true)
    val artifactsEnabled =
        remember(sharedStores.serverFeatureFlags, readyServerId, flagRevision) {
            appShellArtifactsShown(sharedStores.serverFeatureFlags, readyServerId)
        }
    val effectiveAppsEnabled = appsEnabled && !isGuest
    val appPlacesByKey =
        remember(effectiveAppsEnabled, activeSnapshot?.mobilePlaces, activeSnapshot?.placeableApps) {
            if (effectiveAppsEnabled) {
                buildMobileAppPlacesByKey(
                    mobilePlaces = activeSnapshot?.mobilePlaces,
                    placeableApps = activeSnapshot?.placeableApps.orEmpty(),
                )
            } else {
                emptyMap()
            }
        }
    val apiBaseUrl = sharedStores.apiEnvironmentStore.current().apiBaseUrl
    val resolveAppIconUrl: (String?) -> String? =
        remember(apiBaseUrl) {
            { icon -> icon?.let { resolveAppLinkIconUrl(it, apiBaseUrl) } }
        }
    val activePhoneTabKeys =
        remember(enabled, effectiveAppsEnabled, activeSnapshot?.mobilePlaces, artifactsEnabled, isGuest, placeTabCount) {
            appShellDynamicPhoneTabKeys(
                enabled = enabled,
                mobilePlaces = activeSnapshot?.mobilePlaces,
                artifactsEnabled = artifactsEnabled,
                isGuest = isGuest,
                maxPlaceTabs = placeTabCount,
                appsEnabled = effectiveAppsEnabled,
            )
        }
    return AppShellMobilePlacesShellState(
        isDesktopHost = isDesktopHost,
        enabled = enabled,
        appsEnabled = effectiveAppsEnabled,
        store = store,
        storeState = storeState,
        activeSnapshot = activeSnapshot,
        isGuest = isGuest,
        artifactsEnabled = artifactsEnabled,
        activePhoneTabKeys = activePhoneTabKeys,
        placeTabCount = placeTabCount,
        appPlacesByKey = appPlacesByKey,
        resolveAppIconUrl = resolveAppIconUrl,
    )
}

/**
 * Opens an installed App place tapped in the phone Server popover grid, bottom bar, or native
 * tablet rail (`#proj-mobile:#455` Phase 1; Phase 2 will upgrade bottom-bar taps to top-level App
 * tabs inside the shell). Records the App in [MobileRecentlyUsedStore] and opens via
 * [RaftLinkNavigator.openAppEntry].
 */
internal fun appShellOpenMobileAppPlace(
    app: RaftRailPlaceApp,
    accountId: String?,
    serverId: String?,
    resolveAppIconUrl: (String?) -> String?,
    recentlyUsedStore: MobileRecentlyUsedStore,
    linkNavigator: RaftLinkNavigator,
    log: (String) -> Unit,
    source: String,
) {
    log("app_shell_mobile_app_place_open source=$source clientId=${app.clientId}")
    recentlyUsedStore.recordApp(
        accountId = accountId,
        serverId = serverId,
        clientId = app.clientId,
        name = app.name,
        iconUrl = app.iconUrl,
        homepageUrl = app.homepageUrl,
    )
    val scopeOrigin = raftAppEntryOriginOf(app.homepageUrl)
    if (scopeOrigin != null) {
        linkNavigator.openAppEntry(
            app.homepageUrl,
            RaftAppEntryRequest(
                scopeOrigin = scopeOrigin,
                appName = app.name,
                preferredServerId = serverId,
                appLogoUrl = resolveAppIconUrl(app.iconUrl),
                appClientId = app.clientId,
                appHomepageUrl = app.homepageUrl,
            ),
        )
    } else {
        linkNavigator.open(app.homepageUrl)
    }
}

/**
 * Handles tapping an `app:<clientId>` place key on the phone bottom bar, native tablet rail, or
 * Server tab hold-release when `tab_bar_apps_v0` is enabled. Returns true when the key matched a
 * mobile App place (so the caller skips built-in tab selection).
 */
internal fun appShellTryOpenMobileAppTab(
    key: String,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    sharedStores: RaftSharedStoreProvider,
    accountId: String?,
    serverId: String?,
    linkNavigator: RaftLinkNavigator,
    log: (String) -> Unit,
    source: String,
): Boolean {
    if (!mobilePlacesShell.appsEnabled) return false
    val clientId = raftRailAppPlaceClientId(key) ?: return false
    val canonicalKey = "$RaftRailAppPlacePrefix$clientId"
    val app = mobilePlacesShell.appPlacesByKey[canonicalKey] ?: return false
    val cleanServerId = serverId?.takeIf { it.isNotBlank() }
    if (cleanServerId != null && !mobilePlacesShell.store.isFresh(cleanServerId)) {
        mobilePlacesShell.store.reloadAsync(cleanServerId)
    }
    appShellOpenMobileAppPlace(
        app = app,
        accountId = accountId,
        serverId = cleanServerId,
        resolveAppIconUrl = mobilePlacesShell.resolveAppIconUrl,
        recentlyUsedStore = sharedStores.mobileRecentlyUsedStore,
        linkNavigator = linkNavigator,
        log = log,
        source = source,
    )
    return true
}

/**
 * Resolves the active navigation rail items:
 * - Native Android / iOS tablet & foldable with `tab_bar_places_v0` ON -> projects from `mobilePlaces`
 *   (including `search` in its slot so fold/unfold preserves positions 1..4, plus installed Apps
 *   when `tab_bar_apps_v0` is also ON).
 * - Desktop Compose (always) or Android / iOS with `tab_bar_places_v0` OFF -> keeps existing
 *   `rail_places_v0` / `railTabOrder` untouched.
 */
internal fun appShellResolvedRailItems(
    useNativeMobileRailPlaces: Boolean,
    baseRailItems: List<RaftBottomTabItemPayload>,
    searchLabel: String,
    railInlineSecondaryDestination: String?,
    mobilePlacesSnapshot: RaftMobilePlacesSnapshot?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    desktopRailPlacesSnapshot: RaftRailPlacesSnapshot?,
    railTabOrder: List<String>,
    resolveIconUrl: (String?) -> String?,
    appsEnabled: Boolean = false,
    activeAppTabKey: String? = null,
    clearSelection: Boolean = false,
): List<RaftBottomTabItemPayload> {
    if (useNativeMobileRailPlaces) {
        val searchOpen = !clearSelection && activeAppTabKey == null && railInlineSecondaryDestination == AppShellRailSearchKey
        val searchItem =
            RaftBottomTabItemPayload(
                key = AppShellRailSearchKey,
                label = searchLabel,
                iconName = RaftNavPresentation.Rail.iconOf(RaftAppDestination.Search).lucide,
                selected = searchOpen,
            )
        val projected =
            projectNativeTabletRailItemsFromMobilePlaces(
                builtInItems = baseRailItems,
                searchItem = searchItem,
                mobilePlaces = mobilePlacesSnapshot?.mobilePlaces,
                artifactsEnabled = artifactsEnabled,
                isGuest = isGuest,
                appsEnabled = appsEnabled,
                resolveIconUrl = resolveIconUrl,
            )
        return when {
            clearSelection -> projected.map { it.copy(selected = false) }
            activeAppTabKey != null -> {
                val canonicalActive =
                    raftRailAppPlaceClientId(activeAppTabKey)?.let { "$RaftRailAppPlacePrefix$it" } ?: activeAppTabKey
                projected.map { it.copy(selected = it.key == canonicalActive) }
            }
            searchOpen -> projected.map { if (it.key == AppShellRailSearchKey) it else it.copy(selected = false) }
            else -> projected
        }
    }
    return desktopRailPlacesSnapshot?.let { placesSnapshot ->
        projectRailItemsFromServerPlaces(
            builtInItems = baseRailItems,
            snapshot = placesSnapshot,
            resolveIconUrl = resolveIconUrl,
        )
    } ?: baseRailItems.orderedLikeRailTabOrder(railTabOrder)
}

/** Resolves drag-reorder handling for the wide rail (mobile places on native tablet/foldable vs desktop places / account order). */
internal fun appShellResolvedRailTabReorder(
    useNativeMobileRailPlaces: Boolean,
    mobilePlacesStore: SharedMobileRailPlacesStore,
    mobilePlacesLoaded: Boolean,
    useDesktopRailPlaces: Boolean,
    railPlacesStore: SharedRailPlacesStore,
    desktopRailPlacesLoaded: Boolean,
    railTabOrderStore: SharedRailTabOrderStore,
    readyServerId: String?,
    scope: CoroutineScope,
): RaftRailTabReorder {
    val serverId = readyServerId?.takeIf { it.isNotBlank() }
    if (useNativeMobileRailPlaces && mobilePlacesLoaded && serverId != null) {
        return RaftRailTabReorder(
            fixedKeys = emptySet(),
            onOrderChange = { keys ->
                val mobileKeys = keys.mapNotNull(::raftMobilePlaceKeyForShellTab)
                if (mobileKeys.isNotEmpty()) {
                    scope.launch { mobilePlacesStore.saveOrder(serverId, mobileKeys) }
                }
            },
        )
    }
    val useServerPlaces = useDesktopRailPlaces && desktopRailPlacesLoaded && serverId != null
    return RaftRailTabReorder(
        fixedKeys = if (useServerPlaces) RaftRailPlacesFixedItemKeys else emptySet(),
        onOrderChange = { keys ->
            val snapshot = if (useDesktopRailPlaces) railPlacesStore.state.value.activeSnapshot else null
            if (useDesktopRailPlaces && serverId != null && snapshot != null) {
                val reordered =
                    raftRailPlacesWithVisibleReorder(
                        fullKeys = withRaftRailKeptPlaceKeys(snapshot.places.map { it.key }),
                        visibleOrder = keys.mapNotNull(::raftRailPlaceKeyForItemKey),
                    )
                scope.launch { railPlacesStore.savePlaces(serverId, reordered) }
            } else {
                railTabOrderStore.dispatch(
                    SharedRailTabOrderIntent.Reorder(
                        raftRailTabOrderWithVisibleOrder(
                            fullOrder = railTabOrderStore.state.value.order,
                            visibleOrder = keys.mapNotNull(::raftRailTabIdForKey),
                        ),
                    ),
                )
            }
        },
    )
}

/** Resolves server popover grid entries (overflow mobile places when flag ON, legacy list with Settings when OFF). */
internal fun appShellResolvedServerMenuEntries(
    tabBarPlacesEnabled: Boolean,
    defaultEntries: List<RaftServerMenuEntry>,
    mobilePlaces: List<RaftRailPlace>?,
    phoneTabKeys: List<String>,
    wide: Boolean,
    guest: Boolean,
    artifacts: Boolean,
): List<RaftServerMenuEntry> =
    if (tabBarPlacesEnabled) {
        appShellMobileServerMenuEntries(
            mobilePlaces = mobilePlaces,
            phoneTabKeys = phoneTabKeys,
            wide = wide,
            guest = guest,
            artifacts = artifacts,
        )
    } else {
        raftServerMenuEntriesFor(
            entries = defaultEntries,
            wide = wide,
            guest = guest,
            artifacts = artifacts,
        )
    }
