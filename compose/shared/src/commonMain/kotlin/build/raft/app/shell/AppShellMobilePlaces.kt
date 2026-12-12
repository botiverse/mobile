package build.raft.app.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import build.raft.app.RaftAppEntryRequest
import build.raft.app.RaftLucideIconName
import build.raft.app.appShellArtifactsShown
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.MobilePlacesPatchField
import build.raft.app.data.RaftLastCountsPersistStorage
import build.raft.app.data.RaftMobileBarCountDefault
import build.raft.app.data.RaftMobileBarCountMin
import build.raft.app.data.RaftMobileBarCountWireMax
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftMobilePlacesSnapshot
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.RaftRailPlacesSnapshot
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.SettingsServerSidebarOrderSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedMobileRailPlacesState
import build.raft.app.data.SharedMobileRailPlacesStore
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedRailPlacesState
import build.raft.app.data.SharedRailPlacesStore
import build.raft.app.data.SharedRailTabOrderIntent
import build.raft.app.data.SharedRailTabOrderStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.TAB_BAR_APPS_V1_FEATURE_FLAG_KEY
import build.raft.app.data.TAB_BAR_PLACES_V0_FEATURE_FLAG_KEY
import build.raft.app.data.clampWireRaftMobileBarCount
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Minimum number of dynamic place tabs placed before the fixed Server tab on both Android and iOS (1 + 1 = 2). */
internal const val AppShellPhoneMinPlaceTabs: Int = RaftMobileBarCountMin

/** Default number of dynamic place tabs placed before the fixed Server tab on both Android and iOS (4 + 1 = 5). */
internal const val AppShellPhoneDefaultPlaceTabs: Int = RaftMobileBarCountDefault

/** Current default per-platform phone bottom-bar editable place tab cap (4 places + Server = 5 tabs). */
internal const val AppShellPhoneMaxPlaceTabs: Int = 4

/** Maximum dynamic place tabs on Android when the 6-slot bottom bar is enabled (5 places + Server = 6 tabs). */
internal const val AppShellPhoneAndroidMaxPlaceTabs: Int = 5

/**
 * Client-side transition switch for Android's 5th place tab (`#proj-mobile:#464`, Kirby v12).
 *
 * The server dependency `botiverse/slock#17482` (server keeps phone `mobileBarCount` up to 5) shipped
 * in production 1.46.0 on 2026-12-01, so this is now `true` and Android enables the 5th place tab on
 * every host. The gate can be deleted in a later cleanup.
 */
internal const val APP_SHELL_ANDROID_FIVE_PLACE_TAB_BAR_PROD_ENABLED: Boolean = true

/**
 * Whether the 5th editable place tab (6 total bottom-bar slots including Server) is enabled on this
 * device and active API environment.
 *
 * - Always `false` on iOS / non-Android (iPhone stays capped at 4 places + Server).
 * - `true` on Android when [prodEnabled] is `true` OR when [serverBaseUrl] targets a staging or
 *   local development host (`*staging*` host label, `localhost`, `127.0.0.1`, `10.0.2.2`, `::1`).
 * - `false` on production or blank/malformed hosts while [prodEnabled] is `false`.
 */
internal fun appShellAndroidFivePlaceTabBarEnabled(
    serverBaseUrl: String?,
    isAndroid: Boolean = raftPlatformIsAndroid(),
    prodEnabled: Boolean = APP_SHELL_ANDROID_FIVE_PLACE_TAB_BAR_PROD_ENABLED,
): Boolean {
    if (!isAndroid) return false
    if (prodEnabled) return true
    val host = extractHttpHostOrNull(serverBaseUrl) ?: return false
    if (host == "localhost" || host.endsWith(".localhost") || host == "127.0.0.1" || host == "10.0.2.2" || host == "::1") {
        return true
    }
    return host.split('.').any { label -> label.contains("staging") }
}

private fun extractHttpHostOrNull(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val lower = trimmed.lowercase()
    val afterScheme =
        when {
            lower.startsWith("https://") -> lower.removePrefix("https://")
            lower.startsWith("http://") -> lower.removePrefix("http://")
            else -> return null
        }
    val authorityEnd =
        afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd).substringAfterLast('@')
    if (authority.isEmpty() || authority.any { it.isWhitespace() }) return null
    val host =
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return null
            authority.substring(1, close)
        } else {
            authority.substringBefore(':')
        }.trimEnd('.')
    return host.takeIf { it.isNotEmpty() }
}

/** Platform-resolved phone bottom-bar editable place tab cap (`5` on Android when enabled, `4` otherwise). */
internal fun appShellPhoneMaxPlaceTabs(
    isAndroid: Boolean = raftPlatformIsAndroid(),
    allowAndroidFivePlaces: Boolean = false,
): Int = if (isAndroid && allowAndroidFivePlaces) AppShellPhoneAndroidMaxPlaceTabs else AppShellPhoneMaxPlaceTabs

/** Lists every persisted phone tab-count scope written to [SharedPreferenceStore]. */
internal const val MOBILE_PHONE_TAB_COUNT_INDEX_KEY: String = "mobilePhoneTabCount:v1:index"

private const val MOBILE_PHONE_TAB_COUNT_VERSION: Int = 1
private const val MOBILE_PHONE_TAB_COUNT_MAX_SERVERS: Int = 64

internal fun mobilePhoneTabCountStorageKey(accountId: String, serverId: String): String =
    "mobilePhoneTabCount:v1:user:$accountId:server:$serverId"

/**
 * Persisted local phone bottom-bar tab-count preference & server sync watermark for one
 * `(accountId, serverId)` scope:
 * - [count]: user's raw unclamped preference in `1..50`, or `null` when reset / at default (`4`).
 * - [syncedVersion]: last confirmed `mobilePlacesVersion` observed from a `slock#17449+` / `#17482`
 *   server that explicitly carries `"mobileBarCount"`, or `null` when never synced with one.
 */
internal data class MobilePhoneTabCountRecord(
    val count: Int? = null,
    val syncedVersion: Int? = null,
)

internal fun encodeMobilePhoneTabCountRecord(record: MobilePhoneTabCountRecord): String =
    buildJsonObject {
        put("v", MOBILE_PHONE_TAB_COUNT_VERSION)
        record.count?.let { put("count", clampWireRaftMobileBarCount(it)) }
        record.syncedVersion?.takeIf { it >= 0 }?.let { put("syncedVersion", it) }
    }.toString()

internal fun encodeMobilePhoneTabCount(count: Int): String =
    encodeMobilePhoneTabCountRecord(MobilePhoneTabCountRecord(count = count))

internal fun decodeMobilePhoneTabCountRecord(raw: String?): MobilePhoneTabCountRecord? {
    if (raw.isNullOrBlank()) return null
    val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val versionPrimitive = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val version = versionPrimitive.intOrNull?.takeIf { versionPrimitive.content == it.toString() }
    if (version != MOBILE_PHONE_TAB_COUNT_VERSION) return null
    val countPrimitive = (root["count"] as? JsonPrimitive)?.takeIf { !it.isString }
    val rawCount =
        countPrimitive?.let { primitive ->
            primitive.longOrNull
                ?.takeIf { it >= RaftMobileBarCountMin.toLong() && primitive.content == it.toString() }
                ?.coerceAtMost(RaftMobileBarCountWireMax.toLong())
                ?.toInt()
        }
    val syncedVersionPrimitive = (root["syncedVersion"] as? JsonPrimitive)?.takeIf { !it.isString }
    val syncedVersion =
        syncedVersionPrimitive?.let { primitive ->
            primitive.intOrNull?.takeIf { it >= 0 && primitive.content == it.toString() }
        }
    if (rawCount == null && syncedVersion == null) return null
    return MobilePhoneTabCountRecord(count = rawCount, syncedVersion = syncedVersion)
}

internal fun decodeMobilePhoneTabCount(raw: String?): Int? =
    decodeMobilePhoneTabCountRecord(raw)?.count

/** Account × server key for [MobilePhoneTabCountStore]. */
data class MobilePhoneTabCountScope(
    val accountId: String,
    val serverId: String,
)

/**
 * Local per-account × per-server phone bottom-bar place tab count & server sync watermark store:
 * - Persists the user's raw preference (`1..50`, never truncated to the current device's cap)
 *   alongside [MobilePhoneTabCountRecord.syncedVersion] in backward-compatible v1 JSON.
 * - Platform clamping (`1..platformMax`) is applied ONLY at display/edit time in [tabCount] and
 *   [resolveEffectiveMobilePhoneTabCount], so a higher synced count (e.g. `5` set on Android) is
 *   preserved intact on 4-cap devices (iPhone) and never silently cut down.
 */
internal class MobilePhoneTabCountStore(
    preferenceStore: SharedPreferenceStore? = null,
    nowMillis: () -> Long = ::defaultNowMillis,
) {
    private val lock = SynchronizedObject()
    private val loadedScopes = HashSet<MobilePhoneTabCountScope>()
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
    private val mutableState = MutableStateFlow<Map<MobilePhoneTabCountScope, MobilePhoneTabCountRecord>>(emptyMap())
    val state: StateFlow<Map<MobilePhoneTabCountScope, MobilePhoneTabCountRecord>> = mutableState.asStateFlow()

    fun record(accountId: String?, serverId: String?): MobilePhoneTabCountRecord? {
        val scope = scopeOrNull(accountId, serverId) ?: return null
        return synchronized(lock) { ensureLoadedLocked(scope) }
    }

    /** Raw stored preference (`1..50`), or null when unset/reset; never clamped to a platform cap. */
    fun storedCount(accountId: String?, serverId: String?): Int? =
        record(accountId, serverId)?.count

    /** Last server `mobilePlacesVersion` reconciled from a `#17449+` / `#17482` server, or null. */
    fun syncedVersion(accountId: String?, serverId: String?): Int? =
        record(accountId, serverId)?.syncedVersion

    /** Effective displayed tab count clamped to `1..maxCount` (defaulting to [defaultCount]). */
    fun tabCount(
        accountId: String?,
        serverId: String?,
        defaultCount: Int = AppShellPhoneDefaultPlaceTabs,
        maxCount: Int = appShellPhoneMaxPlaceTabs(),
    ): Int {
        val clampedMax = maxCount.coerceIn(AppShellPhoneMinPlaceTabs, RaftMobileBarCountWireMax)
        val clampedDefault = defaultCount.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
        val scope = scopeOrNull(accountId, serverId) ?: return clampedDefault
        val stored = synchronized(lock) { ensureLoadedLocked(scope) }
        return stored?.count?.coerceIn(AppShellPhoneMinPlaceTabs, clampedMax) ?: clampedDefault
    }

    /**
     * Persists a local preference (`1..50`, clamped only to wire sanity bounds) while keeping any
     * existing [MobilePhoneTabCountRecord.syncedVersion] watermark intact.
     */
    fun setTabCount(
        accountId: String?,
        serverId: String?,
        count: Int,
        defaultCount: Int = AppShellPhoneDefaultPlaceTabs,
    ) {
        val wireCount = clampWireRaftMobileBarCount(count)
        val wireDefault = clampWireRaftMobileBarCount(defaultCount)
        val scope = scopeOrNull(accountId, serverId) ?: return
        synchronized(lock) {
            val existingVersion = ensureLoadedLocked(scope)?.syncedVersion
            if (wireCount == wireDefault && existingVersion == null) {
                writeRecordLocked(scope, null)
            } else {
                writeRecordLocked(
                    scope,
                    MobilePhoneTabCountRecord(count = wireCount, syncedVersion = existingVersion),
                )
            }
        }
    }

    /**
     * Mirrors a server-confirmed `(count, syncedVersion)` pair into memory and disk without
     * truncating [count] to any device UI cap.
     */
    fun syncFromServer(
        accountId: String?,
        serverId: String?,
        count: Int?,
        syncedVersion: Int,
    ) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        val normalizedCount = count?.let(::clampWireRaftMobileBarCount)
        val normalizedVersion = syncedVersion.coerceAtLeast(0)
        val next = MobilePhoneTabCountRecord(count = normalizedCount, syncedVersion = normalizedVersion)
        synchronized(lock) {
            val existing = ensureLoadedLocked(scope)
            if (existing == next) return
            writeRecordLocked(scope, next)
        }
    }

    fun resetServer(accountId: String?, serverId: String?) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        synchronized(lock) {
            val existingVersion = ensureLoadedLocked(scope)?.syncedVersion
            if (existingVersion == null) {
                writeRecordLocked(scope, null)
            } else {
                writeRecordLocked(
                    scope,
                    MobilePhoneTabCountRecord(count = null, syncedVersion = existingVersion),
                )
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

    private fun writeRecordLocked(scope: MobilePhoneTabCountScope, record: MobilePhoneTabCountRecord?) {
        loadedScopes += scope
        val current = mutableState.value
        if (record == null || (record.count == null && record.syncedVersion == null)) {
            if (scope in current) mutableState.value = current - scope
            storage?.let { store ->
                runCatching { store.remove(mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId)) }
            }
        } else {
            if (current[scope] != record) {
                mutableState.value = current + (scope to record)
            }
            storage?.let { store ->
                runCatching {
                    store.write(
                        mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId),
                        encodeMobilePhoneTabCountRecord(record),
                    )
                }
            }
        }
    }

    private fun ensureLoadedLocked(scope: MobilePhoneTabCountScope): MobilePhoneTabCountRecord? {
        if (scope in loadedScopes) return mutableState.value[scope]
        loadedScopes += scope
        val store = storage ?: return mutableState.value[scope]
        val decoded =
            runCatching {
                decodeMobilePhoneTabCountRecord(store.read(mobilePhoneTabCountStorageKey(scope.accountId, scope.serverId)))
            }.getOrNull()
        if (decoded != null) {
            mutableState.value = mutableState.value + (scope to decoded)
        }
        return decoded
    }

    private fun scopeOrNull(accountId: String?, serverId: String?): MobilePhoneTabCountScope? {
        val normalizedAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalizedServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return MobilePhoneTabCountScope(accountId = normalizedAccount, serverId = normalizedServer)
    }
}

/**
 * The mobile places snapshot of [serverId] itself (dm:@artin:#223). Read by server id rather than
 * through [SharedMobileRailPlacesState.activeSnapshot]: the store's `activeServerId` is set from a
 * `LaunchedEffect`, so for the frames right after a server switch it still names the previous
 * server, and the bar (plus the local tab-count reconcile) would show server A's places on B.
 */
internal fun appShellMobilePlacesSnapshotFor(
    state: SharedMobileRailPlacesState,
    serverId: String?,
): RaftMobilePlacesSnapshot? {
    val cleanServerId = serverId?.takeIf { it.isNotBlank() } ?: return null
    return state.byServer[cleanServerId]?.snapshot
}

/**
 * The desktop rail places snapshot of [serverId] itself (dm:@artin:#223), read by server id for the
 * same reason as [appShellMobilePlacesSnapshotFor]: the store's `activeServerId` follows a
 * server switch one frame late, so [SharedRailPlacesState.activeSnapshot] would draw A's rail on B.
 */
internal fun appShellRailPlacesSnapshotFor(
    state: SharedRailPlacesState,
    serverId: String?,
): RaftRailPlacesSnapshot? {
    val cleanServerId = serverId?.takeIf { it.isNotBlank() } ?: return null
    return state.byServer[cleanServerId]?.snapshot
}

/**
 * The home snapshot's `sidebar-order` only when it belongs to [readyServerId] (dm:@artin:#223).
 * Right after a server switch `SharedHomeStore` still holds the previous server's content until
 * B's snapshot lands; seeding the places stores from it filed server A's custom tab bar under B,
 * and B's own lower `mobilePlacesVersion` was then rejected as stale, so B kept A's bar.
 */
internal fun appShellHomeSidebarOrderFor(
    content: SharedHomeContentState,
    readyServerId: String?,
): SettingsServerSidebarOrderSnapshot? {
    val cleanServerId = readyServerId?.takeIf { it.isNotBlank() } ?: return null
    val snapshot = (content as? SharedHomeContentState.Content)?.snapshot ?: return null
    if (snapshot.server.id.value != cleanServerId) return null
    return snapshot.sidebarOrder
}

/**
 * Resolves the effective displayed phone bottom-bar place tab count (`1..maxCount`) from
 * server-backed [serverBarCount] (`1..50`, or `null` when unset on server) and local
 * [localTabCount] ([MobilePhoneTabCountStore]):
 * - When [serverBarCount] is valid (`>= 1`): server is always authoritative, clamped ONLY at
 *   display/edit time to `1..clampedMax`.
 * - When [serverBarCount] is null or invalid: falls back to [localTabCount], clamped to
 *   `1..clampedMax` (default 4).
 */
internal fun resolveEffectiveMobilePhoneTabCount(
    serverBarCount: Int?,
    localTabCount: Int,
    maxCount: Int = AppShellPhoneMaxPlaceTabs,
): Int {
    val clampedMax = maxCount.coerceIn(AppShellPhoneMinPlaceTabs, RaftMobileBarCountWireMax)
    val wire = serverBarCount?.takeIf { it >= RaftMobileBarCountMin }?.coerceAtMost(RaftMobileBarCountWireMax)
    return (wire ?: localTabCount).coerceIn(AppShellPhoneMinPlaceTabs, clampedMax)
}

/**
 * Monotonic `mobilePlacesVersion`-driven reconciliation of a [RaftMobilePlacesSnapshot] into
 * [tabCountStore] (replacing fragile in-memory `prev -> null` heuristics):
 * - Pre-`#17449` server (`!snapshot.serverSupportsMobileBarCount`): no-op — never touches local count.
 * - Optimistic write in flight (`snapshot.mobileBarCount != snapshot.confirmedMobileBarCount`): no-op.
 * - Stale older version (`syncedVersion != null && version < syncedVersion`): no-op.
 * - Confirmed non-null `mobileBarCount` (`1..50`): persists the raw unclamped count & version when
 *   `syncedVersion == null || version > syncedVersion || storedCount != confirmedBarCount`.
 * - Confirmed `null` `mobileBarCount`:
 *   - First sync (`syncedVersion == null`): preserves any pre-migration local count AND records
 *     `syncedVersion = version` so a future remote reset at `version + 1` IS detected.
 *   - Strictly newer version (`version > syncedVersion`): genuine remote reset -> resets local
 *     count to default (`null`) and advances `syncedVersion = version` (works across cold restarts!).
 *   - Same version (`version == syncedVersion`): no-op.
 */
internal fun reconcileLocalMobilePhoneTabCountFromSnapshot(
    tabCountStore: MobilePhoneTabCountStore,
    accountId: String?,
    serverId: String?,
    snapshot: RaftMobilePlacesSnapshot?,
) {
    if (snapshot == null) return
    if (!snapshot.serverSupportsMobileBarCount) return
    if (accountId.isNullOrBlank() || serverId.isNullOrBlank()) return
    if (snapshot.mobileBarCount != snapshot.confirmedMobileBarCount) return

    val record = tabCountStore.record(accountId, serverId)
    val storedCount = record?.count
    val syncedVersion = record?.syncedVersion
    val version = snapshot.mobilePlacesVersion
    val confirmedBarCount = snapshot.confirmedMobileBarCount

    if (syncedVersion != null && version < syncedVersion) return

    if (confirmedBarCount != null) {
        if (syncedVersion == null || version > syncedVersion || storedCount != confirmedBarCount) {
            tabCountStore.syncFromServer(
                accountId = accountId,
                serverId = serverId,
                count = confirmedBarCount,
                syncedVersion = version,
            )
        }
    } else {
        when {
            syncedVersion == null -> {
                tabCountStore.syncFromServer(
                    accountId = accountId,
                    serverId = serverId,
                    count = storedCount,
                    syncedVersion = version,
                )
            }
            version > syncedVersion -> {
                tabCountStore.syncFromServer(
                    accountId = accountId,
                    serverId = serverId,
                    count = null,
                    syncedVersion = version,
                )
            }
            else -> Unit
        }
    }
}

/**
 * Decides the `mobileBarCount` wire patch field for an Edit navigation bar commit so a lower-cap
 * device (e.g. iPhone capped at `4`) NEVER clobbers a higher stored count (e.g. `5` set on Android):
 * - Explicit displayed-count change (`nextDisplayedCount != previousDisplayedCount`, e.g. `−`
 *   shrinking `4 -> 3` or `+` growing under cap `3 -> 4` / `4 -> 5`): writes `Set(nextDisplayedCount)`.
 * - Displayed count unchanged (`nextDisplayedCount == previousDisplayedCount`, e.g. drag reorder or
 *   `+` displacing the last tab at a full 4-slot cap):
 *   - If the server already holds a count `>= platformMaxCount` (e.g. `5` on a 4-cap device) or
 *     already matches `nextDisplayedCount`: sends [MobilePlacesPatchField.Unchanged].
 *   - If on a `#17449+` server with `currentServerBarCount == null` while a pre-migration local
 *     count differs from default (`4`): sends `Set(nextDisplayedCount)` so the version bump does
 *     not misclassify the server's `null` as a remote reset.
 *   - Otherwise sends [MobilePlacesPatchField.Unchanged].
 */
internal fun resolveMobileBarCountPatchForEdit(
    previousDisplayedCount: Int,
    nextDisplayedCount: Int,
    platformMaxCount: Int,
    currentServerBarCount: Int?,
    serverSupportsMobileBarCount: Boolean,
): MobilePlacesPatchField<Int?> {
    val clampedNext = clampWireRaftMobileBarCount(nextDisplayedCount)
    if (nextDisplayedCount != previousDisplayedCount) {
        return MobilePlacesPatchField.Set(clampedNext)
    }
    if (!serverSupportsMobileBarCount) {
        return MobilePlacesPatchField.Unchanged
    }
    if (currentServerBarCount != null) {
        if (currentServerBarCount >= platformMaxCount || currentServerBarCount == clampedNext) {
            return MobilePlacesPatchField.Unchanged
        }
        return MobilePlacesPatchField.Set(clampedNext)
    }
    return if (clampedNext != AppShellPhoneDefaultPlaceTabs) {
        MobilePlacesPatchField.Set(clampedNext)
    } else {
        MobilePlacesPatchField.Unchanged
    }
}

/**
 * Commits an Edit navigation bar change atomically (`mobilePlaces` + conditional `mobileBarCount`):
 * - Uses [resolveMobileBarCountPatchForEdit] so list-only reorders and full-cap `+` / drag
 *   displacements on a 4-cap device send `mobileBarCount = Unchanged` and preserve any higher
 *   stored server count (`5`).
 * - Launches `store.saveOrder` with [CoroutineStart.UNDISPATCHED] so optimistic snapshot state
 *   updates synchronously before suspension; on pre-`#17449` servers (or before a snapshot loads),
 *   updates [tabCountStore] locally whenever `barCountPatch` sets a new count.
 */
internal fun commitMobilePlacesEdit(
    serverId: String,
    accountId: String?,
    visibleOrder: List<String>,
    nextDisplayedTabBarCount: Int,
    maxTabBarCount: Int,
    store: SharedMobileRailPlacesStore,
    tabCountStore: MobilePhoneTabCountStore,
    scope: CoroutineScope,
    log: (String) -> Unit = {},
): MobilePlacesPatchField<Int?> {
    val snapshot = store.state.value.byServer[serverId]?.snapshot
    val supportedSnapshot = snapshot?.takeIf { it.serverSupportsMobileBarCount }
    val serverSupportsBarCount = supportedSnapshot != null
    val currentServerBarCount = supportedSnapshot?.mobileBarCount
    val localDisplayedCount =
        tabCountStore.tabCount(
            accountId = accountId,
            serverId = serverId,
            defaultCount = AppShellPhoneDefaultPlaceTabs,
            maxCount = maxTabBarCount,
        )
    val previousDisplayedCount =
        resolveEffectiveMobilePhoneTabCount(
            serverBarCount = currentServerBarCount,
            localTabCount = localDisplayedCount,
            maxCount = maxTabBarCount,
        )
    val barCountPatch =
        resolveMobileBarCountPatchForEdit(
            previousDisplayedCount = previousDisplayedCount,
            nextDisplayedCount = nextDisplayedTabBarCount,
            platformMaxCount = maxTabBarCount,
            currentServerBarCount = currentServerBarCount,
            serverSupportsMobileBarCount = serverSupportsBarCount,
        )
    val barCountLog =
        when (barCountPatch) {
            MobilePlacesPatchField.Unchanged -> "unchanged"
            is MobilePlacesPatchField.Set -> barCountPatch.value?.toString() ?: "null"
        }
    log("app_shell_mobile_places_edit_save serverId=$serverId count=${visibleOrder.size} barCount=$barCountLog")
    if (!serverSupportsBarCount && barCountPatch is MobilePlacesPatchField.Set) {
        val nextCount = barCountPatch.value
        if (nextCount != null) {
            tabCountStore.setTabCount(
                accountId = accountId,
                serverId = serverId,
                count = nextCount,
            )
        } else {
            tabCountStore.resetServer(accountId = accountId, serverId = serverId)
        }
    }
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        store.saveOrder(
            serverId = serverId,
            keys = visibleOrder,
            mobileBarCount = barCountPatch,
        )
    }
    return barCountPatch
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
 * (`tab_bar_apps_v1`, `#proj-mobile:#455`, `#proj-workspace:#502`).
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
    return flags.isEnabled(ServerId(id), TAB_BAR_APPS_V1_FEATURE_FLAG_KEY)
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
 * - When [appsEnabled] is true (`tab_bar_places_v0 && tab_bar_apps_v1`) and `!isGuest`, includes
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
            .take(maxPlaceTabs.coerceIn(AppShellPhoneMinPlaceTabs, RaftMobileBarCountWireMax))
            .ifEmpty { listOf(RaftAppDestination.Chat.id) }
    return placeTabs + AppShellServerTabKey
}

/**
 * First (primary) top-level destination on the phone bottom bar: `"home"` when flag is OFF or
 * default order is active, otherwise the first place tab in [phoneTabKeys] (skipping `more`),
 * including an `app:<clientId>` tab when `tab_bar_apps_v1` is ON.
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
 * - On phones, always includes every visible built-in place NOT currently on [phoneTabKeys], in
 *   exact [mobilePlaces] order (built-ins have no other entry point when the user shrinks the bar).
 * - When [appsEnabled] is false (or for guests), skips `app:` entries (Step 1 parity).
 * - When [appsEnabled] is true (`tab_bar_places_v0 && tab_bar_apps_v1`) and `!guest`, third-party
 *   App places fill ONLY remaining slots in a single row of [AppShellPhoneMoreGridColumns] (4)
 *   tiles so installed Apps never tile into multiple rows or squeeze the server list; all remaining
 *   Apps are reached through the built-in Apps tile (and remain pickable in Edit navigation bar).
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
    val overflow =
        appShellVisibleMobilePlaces(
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
    val builtInCount = overflow.count { it is RaftMobilePopoverPlaceItem.BuiltIn }
    val remainingSlotsForApps = (AppShellPhoneMoreGridColumns - builtInCount).coerceAtLeast(0)
    if (remainingSlotsForApps == 0) {
        return overflow.filterIsInstance<RaftMobilePopoverPlaceItem.BuiltIn>()
    }
    var keptApps = 0
    return overflow.filter { item ->
        when (item) {
            is RaftMobilePopoverPlaceItem.BuiltIn -> true
            is RaftMobilePopoverPlaceItem.App -> {
                if (keptApps < remainingSlotsForApps) {
                    keptApps += 1
                    true
                } else {
                    false
                }
            }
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
                    monochromeIconSource = resolveIconUrl(app.monochromeIconUrl),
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
    val maxPlaceTabs: Int = AppShellPhoneMaxPlaceTabs,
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
    val isAndroidHost = remember { raftPlatformIsAndroid() }
    val apiEnvironment by sharedStores.apiEnvironmentStore.state.collectAsState()
    val apiBaseUrl = apiEnvironment.apiBaseUrl
    val allowAndroidFivePlaces =
        remember(apiBaseUrl, isAndroidHost) {
            appShellAndroidFivePlaceTabBarEnabled(
                serverBaseUrl = apiBaseUrl,
                isAndroid = isAndroidHost,
            )
        }
    val maxPlaceTabs =
        remember(isAndroidHost, allowAndroidFivePlaces) {
            appShellPhoneMaxPlaceTabs(
                isAndroid = isAndroidHost,
                allowAndroidFivePlaces = allowAndroidFivePlaces,
            )
        }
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
        remember(tabCountMap, accountId, readyServerId, maxPlaceTabs) {
            sharedStores.mobilePhoneTabCountStore.tabCount(
                accountId = accountId,
                serverId = readyServerId,
                defaultCount = AppShellPhoneDefaultPlaceTabs,
                maxCount = maxPlaceTabs,
            )
        }
    val activeSnapshot = if (enabled) appShellMobilePlacesSnapshotFor(stateValue, readyServerId) else null
    val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
    val serverSupportsBarCount = supportedSnapshot != null
    val serverBarCount = supportedSnapshot?.mobileBarCount
    val confirmedServerBarCount = supportedSnapshot?.confirmedMobileBarCount
    val snapshotVersion = activeSnapshot?.mobilePlacesVersion
    LaunchedEffect(
        enabled,
        accountId,
        readyServerId,
        snapshotVersion,
        serverSupportsBarCount,
        confirmedServerBarCount,
        serverBarCount,
    ) {
        if (!enabled || activeSnapshot == null) return@LaunchedEffect
        reconcileLocalMobilePhoneTabCountFromSnapshot(
            tabCountStore = sharedStores.mobilePhoneTabCountStore,
            accountId = accountId,
            serverId = readyServerId,
            snapshot = activeSnapshot,
        )
    }
    val placeTabCount =
        remember(serverBarCount, localPlaceTabCount, maxPlaceTabs) {
            resolveEffectiveMobilePhoneTabCount(
                serverBarCount = serverBarCount,
                localTabCount = localPlaceTabCount,
                maxCount = maxPlaceTabs,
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
        maxPlaceTabs = maxPlaceTabs,
        appPlacesByKey = appPlacesByKey,
        resolveAppIconUrl = resolveAppIconUrl,
    )
}

/**
 * Opens an installed App place tapped in the phone Server popover grid, bottom bar, or native
 * tablet rail (`#proj-mobile:#455` Phase 1; Phase 2 will upgrade bottom-bar taps to top-level App
 * tabs inside the shell). Opens via [RaftLinkNavigator.openAppEntry].
 */
internal fun appShellOpenMobileAppPlace(
    app: RaftRailPlaceApp,
    serverId: String?,
    resolveAppIconUrl: (String?) -> String?,
    linkNavigator: RaftLinkNavigator,
    log: (String) -> Unit,
    source: String,
) {
    log("app_shell_mobile_app_place_open source=$source clientId=${app.clientId}")
    val scopeOrigin = raftAppEntryOriginOf(app.homepageUrl)
    if (scopeOrigin != null) {
        linkNavigator.openAppEntry(
            app.homepageUrl,
            RaftAppEntryRequest(
                scopeOrigin = scopeOrigin,
                appName = app.name,
                preferredServerId = serverId,
                appLogoUrl = resolveAppIconUrl(app.iconUrl),
            ),
        )
    } else {
        linkNavigator.open(app.homepageUrl)
    }
}

/**
 * Handles tapping an `app:<clientId>` place key on the phone bottom bar, native tablet rail, or
 * Server tab hold-release when `tab_bar_apps_v1` is enabled. Returns true when the key matched a
 * mobile App place (so the caller skips built-in tab selection).
 */
internal fun appShellTryOpenMobileAppTab(
    key: String,
    mobilePlacesShell: AppShellMobilePlacesShellState,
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
        serverId = cleanServerId,
        resolveAppIconUrl = mobilePlacesShell.resolveAppIconUrl,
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
 *   when `tab_bar_apps_v1` is also ON).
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
