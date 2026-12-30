package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.realtime.shouldRereadWithSocketDown
import build.raft.app.model.MobilePlacesUpdated
import build.raft.app.model.ServerId
import build.raft.app.network.raftValidTraceIdOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Per-server mobile & tablet navigation places (botiverse/slock #16964 + #17449 + #17482; #proj-mobile:#329, #455, #464):
//
//   packages/shared/src/railPlaces.ts     RAIL_MOBILE_PLACE_IDS, RAIL_MOBILE_BAR_MIN (1),
//                                         RAIL_MOBILE_BAR_DEFAULT (4), RAIL_PLACES_MAX (50)
//   GET   /api/servers/:id/sidebar-order  returns optional `mobilePlaces`, `mobilePlacesVersion`,
//                                         `mobileBarCount` (1..50 | null), `placeableApps`
//   PATCH /api/servers/:id/sidebar-order  { mobilePlaces?: string[] | null, mobileBarCount?: 1..50 | null,
//                                           mobilePlacesVersion: number }
//                                         (NO 50-key cap on mobile writes; list-only, count-only, or both)
//                                         409 MOBILE_PLACES_VERSION_CONFLICT returns current
//                                         { error, code, mobilePlacesVersion, mobilePlaces, mobileBarCount }
//   Socket `mobile_places:updated`        { serverId, mobilePlaces, mobilePlacesVersion, mobileBarCount } to `user:<id>`
//   Socket `rail_places:apps_changed`     { serverId } to `server:<id>` -> re-read sidebar-order

/** Built-in phone & tablet navigation places in default order (slock `RAIL_MOBILE_PLACE_IDS`). */
@RaftCoreInternalApi val RaftMobileBuiltInPlaceIds: List<String> =
    listOf("chat", "activity", "tasks", "search", "artifacts", "members", "computers", "apps")

/** Minimum wire `mobileBarCount` accepted by the server (`RAIL_MOBILE_BAR_MIN`). */
@RaftCoreInternalApi const val RaftMobileBarCountMin: Int = 1

/** Default phone bottom-bar place count when wire `mobileBarCount` is null (`RAIL_MOBILE_BAR_DEFAULT`). */
@RaftCoreInternalApi const val RaftMobileBarCountDefault: Int = 4

/** Wire sanity upper bound for `mobileBarCount` matching `slock` `RAIL_PLACES_MAX` (not a UI cap). */
@RaftCoreInternalApi const val RaftMobileBarCountWireMax: Int = 50

@RaftCoreInternalApi const val MobilePlacesVersionConflictCode: String = "MOBILE_PLACES_VERSION_CONFLICT"

private val MobilePlaceBuiltInSet: Set<String> = RaftMobileBuiltInPlaceIds.toSet()
private val mobilePlacesJson = Json { ignoreUnknownKeys = true }

/** Per-server mobile & tablet navigation places snapshot carried by `GET/PATCH /api/servers/:id/sidebar-order`. */
@Serializable
data class RaftMobilePlacesSnapshot(
    val mobilePlaces: List<RaftRailPlace>,
    val mobilePlacesVersion: Int,
    val placeableApps: List<RaftRailPlaceApp> = emptyList(),
    /** How many of [mobilePlaces] (from index 0) the user prefers on the phone bottom bar (`1..50`), or null when unset on server. */
    val mobileBarCount: Int? = null,
    /**
     * Whether the server wire payload explicitly carries a valid `mobileBarCount` field (any whole
     * integer `>= 1` or JSON `null`, as emitted by `slock#17449+` / `#17482`). False on older
     * servers (e.g. prod `v1.45.0`) that omit `"mobileBarCount"`, so local tab-count edits never
     * snap back when the server omits the field.
     */
    val serverSupportsMobileBarCount: Boolean = mobileBarCount != null,
    /**
     * Last server-confirmed `mobileBarCount` (`1..50` or `null`) from `GET`, `PATCH`, `409`, or
     * `mobile_places:updated` — never mutated by optimistic local writes.
     */
    val confirmedMobileBarCount: Int? = if (serverSupportsMobileBarCount) mobileBarCount else null,
)

/** Clamps a non-null phone bottom-bar count into the wire sanity range `1..50` (`RAIL_MOBILE_BAR_MIN..RAIL_PLACES_MAX`). */
@RaftCoreInternalApi fun clampWireRaftMobileBarCount(count: Int): Int =
    count.coerceIn(RaftMobileBarCountMin, RaftMobileBarCountWireMax)

/**
 * Parses an optional wire `mobileBarCount` (any whole positive integer `>= 1`, clamped to
 * [RaftMobileBarCountWireMax] rather than dropped), returning null when absent, JSON `null`,
 * or not a positive whole JSON integer (string/float/boolean/<= 0).
 */
@RaftCoreInternalApi fun parseRaftMobileBarCountOrNull(element: JsonElement?): Int? {
    val primitive = (element as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val longValue = primitive.longOrNull ?: return null
    if (longValue < RaftMobileBarCountMin.toLong() || primitive.content != longValue.toString()) return null
    return longValue.coerceAtMost(RaftMobileBarCountWireMax.toLong()).toInt()
}

/**
 * Whether a wire JSON object explicitly carries a valid `mobileBarCount` field (any whole
 * positive integer `>= 1` or JSON `null`, as emitted by `slock#17449+` / `#17482`). False when
 * the key is absent (older servers such as prod `v1.45.0`) or carries an unrecognized value.
 */
@RaftCoreInternalApi fun hasRaftMobileBarCountField(element: JsonElement?): Boolean =
    element is JsonNull || parseRaftMobileBarCountOrNull(element) != null

/** Tri-state field patch for `PATCH /servers/:id/sidebar-order` mobile places writes. */
@RaftCoreInternalApi sealed interface MobilePlacesPatchField<out T> {
    /** Omit the field from the PATCH body (server keeps its stored value). */
    data object Unchanged : MobilePlacesPatchField<Nothing>

    /** Emit the field explicitly (including JSON `null` when [value] is null). */
    data class Set<T>(val value: T) : MobilePlacesPatchField<T>
}

/** Whether [value] is one of Raft's built-in mobile place ids (`RAIL_MOBILE_PLACE_IDS`). */
@RaftCoreInternalApi fun isRaftMobileBuiltInPlaceId(value: String): Boolean = value in MobilePlaceBuiltInSet

/**
 * Canonical mobile place key (lowercasing App UUIDs), or null for desktop-only (`assistant`, `code`)
 * and unknown keys. `search` IS a built-in mobile place here.
 */
@RaftCoreInternalApi fun canonicalRaftMobilePlaceKey(value: String): String? {
    if (isRaftMobileBuiltInPlaceId(value)) return value
    val clientId = raftRailAppPlaceClientId(value) ?: return null
    return "$RaftRailAppPlacePrefix$clientId"
}

private fun parseMobilePlaceAppElement(element: JsonElement): RaftRailPlaceApp? {
    val obj = element as? JsonObject ?: return null
    val clientId = obj.strictMobileStringOrNull("clientId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val name = obj.strictMobileStringOrNull("name")?.takeIf { it.isNotBlank() } ?: return null
    val homepageUrl = obj.strictMobileStringOrNull("homepageUrl")?.takeIf { it.isNotBlank() } ?: return null
    val iconUrl = obj.strictMobileStringOrNull("iconUrl")?.takeIf { it.isNotBlank() }
    val monochromeIconUrl = obj.strictMobileStringOrNull("monochromeIconUrl")?.takeIf { it.isNotBlank() }
    return RaftRailPlaceApp(
        clientId = clientId.lowercase(),
        name = name,
        iconUrl = iconUrl,
        homepageUrl = homepageUrl,
        monochromeIconUrl = monochromeIconUrl,
    )
}

/** Parses a wire `mobilePlaces` array, deduplicating canonical mobile keys and dropping malformed/unknown entries. */
@RaftCoreInternalApi fun parseRaftMobilePlacesArray(element: JsonElement?): List<RaftRailPlace> {
    val array = element as? JsonArray ?: return emptyList()
    val seen = hashSetOf<String>()
    val result = mutableListOf<RaftRailPlace>()
    for (item in array) {
        val obj = item as? JsonObject ?: continue
        val kind = obj.strictMobileStringOrNull("kind") ?: continue
        val rawKey = obj.strictMobileStringOrNull("key") ?: continue
        val key = canonicalRaftMobilePlaceKey(rawKey) ?: continue
        if (key in seen) continue
        if (kind == RaftRailPlace.KIND_BUILT_IN && isRaftMobileBuiltInPlaceId(key)) {
            seen += key
            result += RaftRailPlace.builtIn(key)
            continue
        }
        if (kind == RaftRailPlace.KIND_APP) {
            val app = obj["app"]?.let(::parseMobilePlaceAppElement) ?: continue
            if (raftRailAppPlaceClientId(key) == app.clientId) {
                seen += key
                result += RaftRailPlace(kind = RaftRailPlace.KIND_APP, key = key, app = app)
            }
        }
    }
    return result
}

/**
 * Parses `mobilePlaces`, `mobilePlacesVersion`, `mobileBarCount`, and `placeableApps` from a
 * sidebar-order response JSON object. Returns null when the response omits `mobilePlaces` or
 * `mobilePlacesVersion` (older server pre-slock #16964).
 */
@RaftCoreInternalApi fun parseRaftMobilePlacesObject(obj: JsonObject): RaftMobilePlacesSnapshot? {
    val placesElement = obj["mobilePlaces"] as? JsonArray ?: return null
    val version = obj.strictMobileNonNegativeIntOrNull("mobilePlacesVersion") ?: return null
    val barCountElement = obj["mobileBarCount"]
    val parsedBarCount = parseRaftMobileBarCountOrNull(barCountElement)
    val supportsBarCount = hasRaftMobileBarCountField(barCountElement)
    return RaftMobilePlacesSnapshot(
        mobilePlaces = parseRaftMobilePlacesArray(placesElement),
        mobilePlacesVersion = version,
        placeableApps = parseRaftRailPlaceAppsArray(obj["placeableApps"]),
        mobileBarCount = parsedBarCount,
        serverSupportsMobileBarCount = supportsBarCount,
        confirmedMobileBarCount = if (supportsBarCount) parsedBarCount else null,
    )
}

/** Parses a raw `GET/PATCH /servers/:id/sidebar-order` JSON body for its mobile places fields. */
@RaftCoreInternalApi fun parseRaftMobilePlacesBody(bodyText: String?): RaftMobilePlacesSnapshot? {
    val text = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val obj = runCatching { mobilePlacesJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
    return parseRaftMobilePlacesObject(obj)
}

/** Parsed body of a `409 MOBILE_PLACES_VERSION_CONFLICT` response. */
@RaftCoreInternalApi data class MobilePlacesConflictPayload(
    val mobilePlacesVersion: Int,
    val mobilePlaces: List<RaftRailPlace>,
    val mobileBarCount: Int? = null,
    val serverSupportsMobileBarCount: Boolean = mobileBarCount != null,
)

/** Parses a `409 MOBILE_PLACES_VERSION_CONFLICT` JSON body; null for any other 409 response. */
@RaftCoreInternalApi fun parseRaftMobilePlacesConflictBody(bodyText: String?): MobilePlacesConflictPayload? {
    val text = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val obj = runCatching { mobilePlacesJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
    if (obj.strictMobileStringOrNull("code") != MobilePlacesVersionConflictCode) return null
    val placesElement = obj["mobilePlaces"] as? JsonArray ?: return null
    val version = obj.strictMobileNonNegativeIntOrNull("mobilePlacesVersion") ?: return null
    val barCountElement = obj["mobileBarCount"]
    val parsedBarCount = parseRaftMobileBarCountOrNull(barCountElement)
    return MobilePlacesConflictPayload(
        mobilePlacesVersion = version,
        mobilePlaces = parseRaftMobilePlacesArray(placesElement),
        mobileBarCount = parsedBarCount,
        serverSupportsMobileBarCount = hasRaftMobileBarCountField(barCountElement),
    )
}

/**
 * Builds the `PATCH /servers/:id/sidebar-order` JSON body for writing `mobilePlaces`,
 * `mobileBarCount`, or both under `mobilePlacesVersion` (slock #17449 + #17482).
 * - Non-null `mobileBarCount` values are clamped to `1..50` (`RAIL_MOBILE_BAR_MIN..RAIL_PLACES_MAX`)
 *   so wire writes stay within server bounds without hardcoding a platform UI cap.
 * - Mobile list writes have NO 50-key cap.
 */
@RaftCoreInternalApi fun buildRaftMobilePlacesPatchBody(
    mobilePlaces: MobilePlacesPatchField<List<String>?> = MobilePlacesPatchField.Unchanged,
    mobileBarCount: MobilePlacesPatchField<Int?> = MobilePlacesPatchField.Unchanged,
    mobilePlacesVersion: Int,
): String {
    require(mobilePlaces !is MobilePlacesPatchField.Unchanged || mobileBarCount !is MobilePlacesPatchField.Unchanged) {
        "PATCH mobile places requires mobilePlaces or mobileBarCount"
    }
    return buildJsonObject {
        when (mobilePlaces) {
            MobilePlacesPatchField.Unchanged -> Unit
            is MobilePlacesPatchField.Set -> {
                val keys = mobilePlaces.value
                if (keys == null) {
                    put("mobilePlaces", JsonNull)
                } else {
                    put(
                        "mobilePlaces",
                        buildJsonArray {
                            keys.forEach { add(JsonPrimitive(it)) }
                        },
                    )
                }
            }
        }
        when (mobileBarCount) {
            MobilePlacesPatchField.Unchanged -> Unit
            is MobilePlacesPatchField.Set -> {
                val count = mobileBarCount.value
                if (count == null) {
                    put("mobileBarCount", JsonNull)
                } else {
                    put("mobileBarCount", clampWireRaftMobileBarCount(count))
                }
            }
        }
        put("mobilePlacesVersion", mobilePlacesVersion)
    }.toString()
}

/**
 * Builds the `PATCH /servers/:id/sidebar-order` JSON body for a mobile places list write (with
 * optional `mobileBarCount`). Emits explicit `"mobilePlaces": null` when resetting to the default
 * list (leaving desktop `places` untouched). Mobile writes have NO 50-key cap.
 */
@RaftCoreInternalApi fun buildRaftMobilePlacesUpdateBody(
    mobilePlaces: List<String>?,
    mobilePlacesVersion: Int,
    mobileBarCount: MobilePlacesPatchField<Int?> = MobilePlacesPatchField.Unchanged,
): String =
    buildRaftMobilePlacesPatchBody(
        mobilePlaces = MobilePlacesPatchField.Set(mobilePlaces),
        mobileBarCount = mobileBarCount,
        mobilePlacesVersion = mobilePlacesVersion,
    )

/** Projects [keys] into [RaftRailPlace] entries using known App metadata from [knownPlaces] and [placeableApps]. */
@RaftCoreInternalApi fun raftMobilePlacesForKeys(
    keys: List<String>,
    knownPlaces: List<RaftRailPlace>,
    placeableApps: List<RaftRailPlaceApp>,
): List<RaftRailPlace> {
    val appsById = linkedMapOf<String, RaftRailPlaceApp>()
    placeableApps.forEach { app -> appsById[app.clientId.lowercase()] = app }
    knownPlaces.forEach { place -> place.app?.let { app -> appsById[app.clientId.lowercase()] = app } }
    val seen = hashSetOf<String>()
    return keys.mapNotNull { raw ->
        val key = canonicalRaftMobilePlaceKey(raw) ?: return@mapNotNull null
        if (!seen.add(key)) return@mapNotNull null
        if (isRaftMobileBuiltInPlaceId(key)) {
            RaftRailPlace.builtIn(key)
        } else {
            val clientId = raftRailAppPlaceClientId(key) ?: return@mapNotNull null
            appsById[clientId]?.let { app -> RaftRailPlace(kind = RaftRailPlace.KIND_APP, key = key, app = app) }
        }
    }
}

/**
 * Applies a reorder of the visible place keys ([visibleOrder]) onto the server's full stored list
 * ([fullKeys]), preserving hidden places (e.g. feature-flagged / guest-gated built-ins and `app:`
 * entries in Phase 1) in their existing slots. Returns [fullKeys] unchanged if [visibleOrder] is
 * not a permutation of visible entries present in [fullKeys].
 */
@RaftCoreInternalApi fun raftMobilePlacesWithVisibleReorder(
    fullKeys: List<String>,
    visibleOrder: List<String>,
): List<String> {
    val canonicalFull = fullKeys.mapNotNull(::canonicalRaftMobilePlaceKey).distinct()
    val shown = visibleOrder.mapNotNull(::canonicalRaftMobilePlaceKey).filter { it in canonicalFull }.distinct()
    if (shown.size != visibleOrder.size) return canonicalFull
    val shownSet = shown.toSet()
    val moved = shown.iterator()
    return canonicalFull.map { key -> if (key in shownSet) moved.next() else key }
}

/**
 * Merges a caller-supplied ordered key list ([requestedKeys]) with the server's stored [fullKeys]
 * so hidden places (e.g. unavailable built-ins or unshown `app:` entries) are never dropped:
 * - When every canonical key in [requestedKeys] already exists in [fullKeys], applies a
 *   slot-preserving reorder ([raftMobilePlacesWithVisibleReorder]).
 * - When [requestedKeys] includes newly added keys not yet in [fullKeys], keeps [requestedKeys]
 *   in order and appends any unseen keys from [fullKeys] at the tail.
 */
@RaftCoreInternalApi fun mergeRaftMobilePlacesOrder(
    fullKeys: List<String>,
    requestedKeys: List<String>,
): List<String> {
    val canonicalFull = fullKeys.mapNotNull(::canonicalRaftMobilePlaceKey).distinct()
    val canonicalRequested = requestedKeys.mapNotNull(::canonicalRaftMobilePlaceKey).distinct()
    if (canonicalRequested.isEmpty()) return canonicalFull
    val fullSet = canonicalFull.toSet()
    if (canonicalRequested.all { it in fullSet }) {
        return raftMobilePlacesWithVisibleReorder(canonicalFull, canonicalRequested)
    }
    val requestedSet = canonicalRequested.toSet()
    return canonicalRequested + canonicalFull.filter { it !in requestedSet }
}

/** Wire result of `PATCH /servers/:id/sidebar-order` for mobile places. */
@RaftCoreInternalApi sealed interface MobilePlacesSaveWireResult {
    data class Saved(val snapshot: RaftMobilePlacesSnapshot) : MobilePlacesSaveWireResult
    data class Conflict(val payload: MobilePlacesConflictPayload, val traceId: String?) : MobilePlacesSaveWireResult
    data class Failed(val error: ScreenError) : MobilePlacesSaveWireResult
}

@RaftCoreInternalApi interface MobilePlacesDataSource {
    /** Reads `GET /servers/:id/sidebar-order` and returns its mobile places snapshot (null on older servers). */
    suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?>

    /** Writes `PATCH /servers/:id/sidebar-order` with `mobilePlaces`, `mobileBarCount`, or both under `mobilePlacesVersion`. */
    suspend fun saveServerMobilePlaces(
        serverId: String,
        mobilePlaces: MobilePlacesPatchField<List<String>?>,
        mobileBarCount: MobilePlacesPatchField<Int?> = MobilePlacesPatchField.Unchanged,
        mobilePlacesVersion: Int,
    ): MobilePlacesSaveWireResult
}

@RaftCoreInternalApi class NetworkMobilePlacesDataSource(
    private val networkClient: RaftNetworkClient,
) : MobilePlacesDataSource {
    override suspend fun readServerMobilePlaces(serverId: String): DataResult<RaftMobilePlacesSnapshot?> =
        try {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Background,
                    path = "servers/$serverId/sidebar-order",
                    serverIdOverride = ServerId(serverId),
                )
            val traceId = if (response.code == 0) null else raftValidTraceIdOrNull(response.traceId)
            if (!response.isSuccessful) {
                val body = response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
                val envelope = if (response.code > 0) parseHttpErrorEnvelope(body) else null
                DataResult.Error(
                    ScreenError(
                        code = "mobile_places_http_${response.code}",
                        retryable = response.code >= 500 || response.code == 0,
                        serverMessage = envelope?.serverMessage,
                        serverCode = envelope?.serverCode,
                        traceId = traceId,
                    ),
                )
            } else {
                DataResult.Content(parseRaftMobilePlacesBody(response.bodyText))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "network_unavailable", retryable = true, traceId = null))
        }

    override suspend fun saveServerMobilePlaces(
        serverId: String,
        mobilePlaces: MobilePlacesPatchField<List<String>?>,
        mobileBarCount: MobilePlacesPatchField<Int?>,
        mobilePlacesVersion: Int,
    ): MobilePlacesSaveWireResult =
        try {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "servers/$serverId/sidebar-order",
                    method = "PATCH",
                    serverIdOverride = ServerId(serverId),
                    bodyText =
                        buildRaftMobilePlacesPatchBody(
                            mobilePlaces = mobilePlaces,
                            mobileBarCount = mobileBarCount,
                            mobilePlacesVersion = mobilePlacesVersion,
                        ),
                )
            val traceId = if (response.code == 0) null else raftValidTraceIdOrNull(response.traceId)
            val body =
                if (response.isSuccessful) {
                    response.bodyText
                } else {
                    response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
                }
            when {
                response.isSuccessful -> {
                    val parsed = parseRaftMobilePlacesBody(body)
                    if (parsed != null) {
                        MobilePlacesSaveWireResult.Saved(parsed)
                    } else {
                        MobilePlacesSaveWireResult.Failed(
                            ScreenError(code = "mobile_places_contract_mismatch", retryable = false, traceId = traceId),
                        )
                    }
                }
                response.code == 409 -> {
                    val conflict = parseRaftMobilePlacesConflictBody(body)
                    if (conflict != null) {
                        MobilePlacesSaveWireResult.Conflict(conflict, traceId)
                    } else {
                        val envelope = parseHttpErrorEnvelope(body)
                        MobilePlacesSaveWireResult.Failed(
                            ScreenError(
                                code = "mobile_places_http_409",
                                retryable = false,
                                serverMessage = envelope?.serverMessage,
                                serverCode = envelope?.serverCode,
                                traceId = traceId,
                            ),
                        )
                    }
                }
                else -> {
                    val envelope = if (response.code > 0) parseHttpErrorEnvelope(body) else null
                    MobilePlacesSaveWireResult.Failed(
                        ScreenError(
                            code = "mobile_places_http_${response.code}",
                            retryable = response.code >= 500 || response.code == 0,
                            serverMessage = envelope?.serverMessage,
                            serverCode = envelope?.serverCode,
                            traceId = traceId,
                        ),
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            MobilePlacesSaveWireResult.Failed(ScreenError(code = "network_unavailable", retryable = true, traceId = null))
        }
}

@RaftCoreInternalApi data class ServerMobilePlacesEntry(
    val snapshot: RaftMobilePlacesSnapshot,
    val loadedAtMs: Long,
)

@RaftCoreInternalApi data class SharedMobileRailPlacesState(
    val accountId: String? = null,
    val activeServerId: String? = null,
    val byServer: Map<String, ServerMobilePlacesEntry> = emptyMap(),
    val effect: SharedRailPlacesEffect? = null,
) {
    val activeSnapshot: RaftMobilePlacesSnapshot?
        get() = activeServerId?.let { byServer[it]?.snapshot }
}

/**
 * Per-server phone & native tablet/foldable navigation places store (botiverse/slock #16964,
 * `#proj-mobile:#329`).
 *
 * - Gated per server via [isServerEnabled] (`tab_bar_places_v0`, never enabled on Desktop Compose).
 * - Seeded from `GET /servers/:id/sidebar-order` snapshots loaded by `SharedHomeStore`, with
 *   single-flight reloads on `permission-updates:changed`, foreground return, and reconnect.
 * - Live `mobile_places:updated` events update `mobilePlaces` + `mobilePlacesVersion` immediately
 *   when the version is at least the stored one (preserving `placeableApps`).
 * - Writes serialize per server so rapid edits chain onto the version returned by the prior write;
 *   [saveOrder] preserves hidden places cleanly; [reset] sends `mobilePlaces: null`; `409
 *   MOBILE_PLACES_VERSION_CONFLICT` adopts the server's latest list and surfaces
 *   [SharedRailPlacesEffect.Conflict]; other errors restore the previous list.
 * - Internal bookkeeping and state transitions are guarded by [stateLock] so UI calls and off-main
 *   [scope] coroutines never race.
 */
@RaftCoreInternalApi class SharedMobileRailPlacesStore(
    private val dataSource: MobilePlacesDataSource,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = ::defaultNowMillis,
    private val logger: (String) -> Unit = {},
    private val isServerEnabled: (String) -> Boolean = { true },
) {
    private val stateLock = SynchronizedObject()
    private val mutableState = MutableStateFlow(SharedMobileRailPlacesState())
    val state: StateFlow<SharedMobileRailPlacesState> = mutableState.asStateFlow()

    private var accountEpoch = 0L
    private var surfaceActive = false
    private val saveMutexByServer = linkedMapOf<String, Mutex>()
    private val savesInFlightByServer = linkedMapOf<String, Int>()
    private val saveGenerationByServer = linkedMapOf<String, Long>()
    private val reloadDeferredByServer = linkedMapOf<String, CompletableDeferred<Unit>>()

    fun setAccount(accountId: String?) {
        val completedReloads: List<CompletableDeferred<Unit>> =
            synchronized(stateLock) {
                val current = mutableState.value
                if (current.accountId == accountId) return@synchronized emptyList()
                accountEpoch += 1
                savesInFlightByServer.clear()
                saveGenerationByServer.clear()
                val pending = reloadDeferredByServer.values.toList()
                reloadDeferredByServer.clear()
                mutableState.value = SharedMobileRailPlacesState(accountId = accountId, activeServerId = current.activeServerId)
                pending
            }
        completedReloads.forEach { it.complete(Unit) }
    }

    fun setActiveServer(serverId: String?) {
        val shouldReload =
            synchronized(stateLock) {
                val current = mutableState.value
                if (current.activeServerId == serverId) return@synchronized false
                mutableState.value = current.copy(activeServerId = serverId)
                serverId != null && surfaceActive
            }
        if (shouldReload && serverId != null && isServerEnabled(serverId)) {
            reloadAsync(serverId)
        }
    }

    fun setSurfaceActive(active: Boolean) {
        val reloadServerId =
            synchronized(stateLock) {
                val becameActive = active && !surfaceActive
                surfaceActive = active
                val serverId = mutableState.value.activeServerId
                if (becameActive && serverId != null && serverId !in mutableState.value.byServer) serverId else null
            }
        if (reloadServerId != null && isServerEnabled(reloadServerId)) {
            reloadAsync(reloadServerId)
        }
    }

    fun consumeEffect() {
        synchronized(stateLock) {
            if (mutableState.value.effect != null) {
                mutableState.value = mutableState.value.copy(effect = null)
            }
        }
    }

    fun followAppLifecycle(
        appForeground: Flow<Boolean>,
        socketDownForMillis: (serverId: String) -> Long? = ProcessRaftSocketDowntime::downForMillis,
    ): Job =
        scope.launch {
            var previous: Boolean? = null
            appForeground.collect { foreground ->
                val returned = foreground && previous == false
                previous = foreground
                val (serverId, active) =
                    synchronized(stateLock) {
                        mutableState.value.activeServerId to surfaceActive
                    }
                if (
                    returned &&
                    active &&
                    serverId != null &&
                    isServerEnabled(serverId) &&
                    shouldRereadWithSocketDown(socketDownForMillis(serverId))
                ) {
                    reloadAsync(serverId)
                }
            }
        }

    /** Seeds or refreshes from any `GET/PATCH /servers/:id/sidebar-order` snapshot. */
    fun applySidebarOrderSnapshot(serverId: String, snapshot: RaftMobilePlacesSnapshot?) {
        if (snapshot == null) return
        if (!isServerEnabled(serverId)) return
        val loadedAt = nowMs()
        synchronized(stateLock) {
            if ((savesInFlightByServer[serverId] ?: 0) > 0) return
            val existing = mutableState.value.byServer[serverId]?.snapshot
            if (existing != null && snapshot.mobilePlacesVersion < existing.mobilePlacesVersion) return
            updateServerEntryLocked(serverId, ServerMobilePlacesEntry(snapshot = snapshot, loadedAtMs = loadedAt))
        }
    }

    /** Applies a live `mobile_places:updated` socket event when it is at or ahead of the current version. */
    fun applyRealtimeUpdated(event: MobilePlacesUpdated) {
        val serverId = event.serverId.value
        if (!isServerEnabled(serverId)) return
        val loadedAt = nowMs()
        synchronized(stateLock) {
            if ((savesInFlightByServer[serverId] ?: 0) > 0) return
            val existing = mutableState.value.byServer[serverId]
            if (existing != null && event.mobilePlacesVersion < existing.snapshot.mobilePlacesVersion) return
            val effectiveBarCount = if (event.serverSupportsMobileBarCount) event.mobileBarCount else null
            val nextSnapshot =
                if (existing != null) {
                    existing.snapshot.copy(
                        mobilePlaces = event.mobilePlaces,
                        mobilePlacesVersion = event.mobilePlacesVersion,
                        mobileBarCount = effectiveBarCount,
                        serverSupportsMobileBarCount = event.serverSupportsMobileBarCount,
                        confirmedMobileBarCount = effectiveBarCount,
                    )
                } else {
                    RaftMobilePlacesSnapshot(
                        mobilePlaces = event.mobilePlaces,
                        mobilePlacesVersion = event.mobilePlacesVersion,
                        placeableApps = event.mobilePlaces.mapNotNull { it.app },
                        mobileBarCount = effectiveBarCount,
                        serverSupportsMobileBarCount = event.serverSupportsMobileBarCount,
                        confirmedMobileBarCount = effectiveBarCount,
                    )
                }
            updateServerEntryLocked(
                serverId,
                ServerMobilePlacesEntry(
                    snapshot = nextSnapshot,
                    loadedAtMs = existing?.loadedAtMs ?: loadedAt,
                ),
            )
        }
    }

    /** Handles `permission-updates:changed`: reloads mobile places if [serverId] is currently loaded/active. */
    fun onPermissionUpdatesChanged(serverId: String) {
        if (!isServerEnabled(serverId)) return
        val state = mutableState.value
        if (state.activeServerId == serverId || serverId in state.byServer) {
            reloadAsync(serverId)
        }
    }

    /** Handles `rail_places:apps_changed`: reloads mobile places if [serverId] is currently loaded/active. */
    fun onRailPlacesAppsChanged(serverId: String) {
        if (!isServerEnabled(serverId)) return
        val state = mutableState.value
        if (state.activeServerId == serverId || serverId in state.byServer) {
            reloadAsync(serverId)
        }
    }

    fun isFresh(serverId: String, maxAgeMs: Long = RaftRailPlacesFreshMs): Boolean {
        if (!isServerEnabled(serverId)) return false
        val loadedAtMs =
            synchronized(stateLock) {
                val entry = mutableState.value.byServer[serverId] ?: return false
                if (serverId in reloadDeferredByServer) return false
                entry.loadedAtMs
            }
        return (nowMs() - loadedAtMs) < maxAgeMs
    }

    fun usableApp(serverId: String, clientId: String): RaftRailPlaceApp? {
        if (!isServerEnabled(serverId)) return null
        val snapshot = mutableState.value.byServer[serverId]?.snapshot ?: return null
        val target = clientId.lowercase()
        return snapshot.placeableApps.firstOrNull { it.clientId.lowercase() == target }
    }

    /**
     * The usable App on [serverId] (from `placeableApps` or `mobilePlaces`) whose homepage is on
     * [url]'s origin, or null (`#proj-mobile:#452`).
     */
    fun usableAppOn(serverId: String, url: String): RaftRailPlaceApp? {
        if (!isServerEnabled(serverId)) return null
        val origin = raftRailPlaceOriginOf(url) ?: return null
        val snapshot = mutableState.value.byServer[serverId]?.snapshot ?: return null
        return snapshot.placeableApps.firstOrNull { app -> raftRailPlaceOriginOf(app.homepageUrl) == origin }
            ?: snapshot.mobilePlaces.firstNotNullOfOrNull { place ->
                place.app?.takeIf { app -> raftRailPlaceOriginOf(app.homepageUrl) == origin }
            }
    }

    fun reloadAsync(serverId: String) {
        if (!isServerEnabled(serverId)) return
        scope.launch { reload(serverId) }
    }

    /**
     * Triggers an async reload only when [serverId] has no in-flight reload and its last snapshot
     * is older than [maxAgeMs] (#wg-mobile-feedback:#401). Used by automatic freshness signals so
     * back-to-back Foreground / NetworkRestored / Reconnect / Home-seed events do not repeat
     * `GET /servers/:id/sidebar-order` within seconds.
     */
    fun reloadIfStaleAsync(
        serverId: String,
        maxAgeMs: Long = RaftSidebarOrderBurstCoalesceMs,
    ): Boolean {
        if (!isServerEnabled(serverId)) return false
        val shouldSkip =
            synchronized(stateLock) {
                if (serverId in reloadDeferredByServer) return@synchronized true
                val entry = mutableState.value.byServer[serverId] ?: return@synchronized false
                (nowMs() - entry.loadedAtMs) < maxAgeMs
            }
        if (shouldSkip) return false
        reloadAsync(serverId)
        return true
    }

    /** Alias for [reload]: single-flight refresh of `GET /servers/:id/sidebar-order` for [serverId]. */
    suspend fun refresh(serverId: String) = reload(serverId)

    /** Single-flight reload of `GET /servers/:id/sidebar-order` for [serverId]. */
    suspend fun reload(serverId: String) {
        if (!isServerEnabled(serverId)) return
        var existingReload: CompletableDeferred<Unit>? = null
        var deferred: CompletableDeferred<Unit>? = null
        var epoch = 0L
        var gen = 0L
        synchronized(stateLock) {
            val inFlight = reloadDeferredByServer[serverId]
            if (inFlight != null) {
                existingReload = inFlight
            } else {
                val created = CompletableDeferred<Unit>()
                reloadDeferredByServer[serverId] = created
                deferred = created
                epoch = accountEpoch
                gen = saveGenerationByServer[serverId] ?: 0L
            }
        }
        existingReload?.let { existing ->
            existing.await()
            return
        }
        val activeDeferred = deferred ?: return
        try {
            val result = dataSource.readServerMobilePlaces(serverId)
            if (!isServerEnabled(serverId)) return
            if (result is DataResult.Content && result.data != null) {
                val parsed = result.data
                val loadedAt = nowMs()
                synchronized(stateLock) {
                    if (epoch != accountEpoch) return@synchronized
                    if (gen != (saveGenerationByServer[serverId] ?: 0L)) return@synchronized
                    if ((savesInFlightByServer[serverId] ?: 0) > 0) return@synchronized
                    val existing = mutableState.value.byServer[serverId]?.snapshot
                    if (existing == null || parsed.mobilePlacesVersion >= existing.mobilePlacesVersion) {
                        updateServerEntryLocked(serverId, ServerMobilePlacesEntry(snapshot = parsed, loadedAtMs = loadedAt))
                    }
                }
            }
        } finally {
            synchronized(stateLock) {
                if (reloadDeferredByServer[serverId] === activeDeferred) {
                    reloadDeferredByServer.remove(serverId)
                }
            }
            activeDeferred.complete(Unit)
        }
    }

    /**
     * Saves a reordered/updated mobile place list ([keys]) and optionally [mobileBarCount] for
     * [serverId] in one PATCH, preserving any hidden built-ins or `app:` entries from the server's
     * stored list cleanly.
     */
    suspend fun saveOrder(
        serverId: String,
        keys: List<String>,
        mobileBarCount: MobilePlacesPatchField<Int?> = MobilePlacesPatchField.Unchanged,
        emitEffect: Boolean = true,
    ): RailPlacesSaveOutcome {
        if (!isServerEnabled(serverId)) return RailPlacesSaveOutcome.Skipped
        val beforeEntry = mutableState.value.byServer[serverId] ?: return RailPlacesSaveOutcome.Skipped
        val mergedKeys = mergeRaftMobilePlacesOrder(beforeEntry.snapshot.mobilePlaces.map { it.key }, keys)
        return savePatch(
            serverId = serverId,
            wireKeys = MobilePlacesPatchField.Set(mergedKeys),
            wireBarCount = mobileBarCount,
            emitEffect = emitEffect,
        )
    }

    /** Saves only `mobileBarCount` (`1..50`, clamped on wire, or `null` to clear) without rewriting `mobilePlaces`. */
    suspend fun saveBarCount(
        serverId: String,
        mobileBarCount: Int?,
        emitEffect: Boolean = true,
    ): RailPlacesSaveOutcome =
        savePatch(
            serverId = serverId,
            wireKeys = MobilePlacesPatchField.Unchanged,
            wireBarCount = MobilePlacesPatchField.Set(mobileBarCount),
            emitEffect = emitEffect,
        )

    /**
     * Resets [serverId]'s mobile places to the default order (`"mobilePlaces": null`), leaving
     * desktop `places` untouched; the server clears `mobileBarCount` to `null` as well.
     */
    suspend fun reset(
        serverId: String,
        emitEffect: Boolean = true,
    ): RailPlacesSaveOutcome =
        savePatch(
            serverId = serverId,
            wireKeys = MobilePlacesPatchField.Set(null),
            wireBarCount = MobilePlacesPatchField.Unchanged,
            emitEffect = emitEffect,
        )

    private suspend fun savePatch(
        serverId: String,
        wireKeys: MobilePlacesPatchField<List<String>?>,
        wireBarCount: MobilePlacesPatchField<Int?>,
        emitEffect: Boolean,
    ): RailPlacesSaveOutcome {
        if (!isServerEnabled(serverId)) return RailPlacesSaveOutcome.Skipped
        if (wireKeys is MobilePlacesPatchField.Unchanged && wireBarCount is MobilePlacesPatchField.Unchanged) {
            return RailPlacesSaveOutcome.Skipped
        }
        val canonicalKeysPatch: MobilePlacesPatchField<List<String>?> =
            when (wireKeys) {
                MobilePlacesPatchField.Unchanged -> MobilePlacesPatchField.Unchanged
                is MobilePlacesPatchField.Set ->
                    MobilePlacesPatchField.Set(wireKeys.value?.mapNotNull(::canonicalRaftMobilePlaceKey)?.distinct())
            }
        val clampedBarCountPatch: MobilePlacesPatchField<Int?> =
            when (wireBarCount) {
                MobilePlacesPatchField.Unchanged -> MobilePlacesPatchField.Unchanged
                is MobilePlacesPatchField.Set ->
                    MobilePlacesPatchField.Set(wireBarCount.value?.let(::clampWireRaftMobileBarCount))
            }
        var beforeEntry: ServerMobilePlacesEntry? = null
        var epoch = 0L
        var gen = 0L
        var mutex: Mutex? = null
        synchronized(stateLock) {
            val existing = mutableState.value.byServer[serverId] ?: return@synchronized
            beforeEntry = existing
            epoch = accountEpoch
            gen = (saveGenerationByServer[serverId] ?: 0L) + 1L
            saveGenerationByServer[serverId] = gen
            val optimisticPlaces =
                when (canonicalKeysPatch) {
                    MobilePlacesPatchField.Unchanged -> existing.snapshot.mobilePlaces
                    is MobilePlacesPatchField.Set -> {
                        val keys = canonicalKeysPatch.value
                        if (keys != null) {
                            raftMobilePlacesForKeys(
                                keys = keys,
                                knownPlaces = existing.snapshot.mobilePlaces,
                                placeableApps = existing.snapshot.placeableApps,
                            )
                        } else {
                            RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) +
                                existing.snapshot.placeableApps
                                    .sortedWith(compareBy<RaftRailPlaceApp> { it.name.lowercase() }.thenBy { it.clientId })
                                    .map(RaftRailPlace::app)
                        }
                    }
                }
            val optimisticBarCount =
                if (!existing.snapshot.serverSupportsMobileBarCount) {
                    existing.snapshot.mobileBarCount
                } else {
                    when (clampedBarCountPatch) {
                        is MobilePlacesPatchField.Set -> clampedBarCountPatch.value
                        MobilePlacesPatchField.Unchanged ->
                            if (canonicalKeysPatch is MobilePlacesPatchField.Set && canonicalKeysPatch.value == null) {
                                null
                            } else {
                                existing.snapshot.mobileBarCount
                            }
                    }
                }
            updateServerEntryLocked(
                serverId,
                existing.copy(
                    snapshot =
                        existing.snapshot.copy(
                            mobilePlaces = optimisticPlaces,
                            mobileBarCount = optimisticBarCount,
                        ),
                ),
            )
            mutex = saveMutexByServer.getOrPut(serverId) { Mutex() }
        }
        val initialEntry = beforeEntry ?: return RailPlacesSaveOutcome.Skipped
        val serverMutex = mutex ?: return RailPlacesSaveOutcome.Skipped
        return serverMutex.withLock {
            val currentEntry =
                synchronized(stateLock) {
                    if (epoch != accountEpoch) return@synchronized null
                    val latest = mutableState.value.byServer[serverId] ?: return@synchronized null
                    savesInFlightByServer[serverId] = (savesInFlightByServer[serverId] ?: 0) + 1
                    latest
                } ?: return@withLock RailPlacesSaveOutcome.Skipped
            val keyCountSummary =
                when (canonicalKeysPatch) {
                    MobilePlacesPatchField.Unchanged -> "unchanged"
                    is MobilePlacesPatchField.Set -> (canonicalKeysPatch.value?.size ?: -1).toString()
                }
            val barCountSummary =
                when (clampedBarCountPatch) {
                    MobilePlacesPatchField.Unchanged -> "unchanged"
                    is MobilePlacesPatchField.Set -> clampedBarCountPatch.value?.toString() ?: "null"
                }
            logger(
                "mobile_places_save_start serverId=$serverId version=${currentEntry.snapshot.mobilePlacesVersion} " +
                    "count=$keyCountSummary barCount=$barCountSummary",
            )
            val wire =
                try {
                    dataSource.saveServerMobilePlaces(
                        serverId = serverId,
                        mobilePlaces = canonicalKeysPatch,
                        mobileBarCount = clampedBarCountPatch,
                        mobilePlacesVersion = currentEntry.snapshot.mobilePlacesVersion,
                    )
                } finally {
                    synchronized(stateLock) {
                        if (epoch == accountEpoch) {
                            val remaining = (savesInFlightByServer[serverId] ?: 1) - 1
                            if (remaining <= 0) savesInFlightByServer.remove(serverId) else savesInFlightByServer[serverId] = remaining
                        }
                    }
                }
            val now = nowMs()
            var logLine: String? = null
            val outcome =
                synchronized(stateLock) {
                    if (epoch != accountEpoch) return@synchronized RailPlacesSaveOutcome.Skipped
                    when (wire) {
                        is MobilePlacesSaveWireResult.Saved -> {
                            logLine =
                                "mobile_places_save_result serverId=$serverId outcome=saved " +
                                    "version=${wire.snapshot.mobilePlacesVersion} barCount=${wire.snapshot.mobileBarCount}"
                            if (gen == (saveGenerationByServer[serverId] ?: 0L)) {
                                updateServerEntryLocked(serverId, ServerMobilePlacesEntry(snapshot = wire.snapshot, loadedAtMs = now))
                            } else {
                                val latest = mutableState.value.byServer[serverId]
                                if (latest != null) {
                                    updateServerEntryLocked(
                                        serverId,
                                        latest.copy(
                                            snapshot =
                                                latest.snapshot.copy(
                                                    mobilePlacesVersion = wire.snapshot.mobilePlacesVersion,
                                                    placeableApps = wire.snapshot.placeableApps,
                                                    serverSupportsMobileBarCount = wire.snapshot.serverSupportsMobileBarCount,
                                                    confirmedMobileBarCount = wire.snapshot.confirmedMobileBarCount,
                                                ),
                                            loadedAtMs = now,
                                        ),
                                    )
                                }
                            }
                            RailPlacesSaveOutcome.Saved
                        }
                        is MobilePlacesSaveWireResult.Conflict -> {
                            logLine =
                                "mobile_places_save_result serverId=$serverId outcome=conflict " +
                                    "version=${wire.payload.mobilePlacesVersion} barCount=${wire.payload.mobileBarCount}"
                            val latest = mutableState.value.byServer[serverId] ?: currentEntry
                            val effectiveBarCount =
                                if (wire.payload.serverSupportsMobileBarCount) wire.payload.mobileBarCount else null
                            updateServerEntryLocked(
                                serverId,
                                ServerMobilePlacesEntry(
                                    snapshot =
                                        latest.snapshot.copy(
                                            mobilePlaces = wire.payload.mobilePlaces,
                                            mobilePlacesVersion = wire.payload.mobilePlacesVersion,
                                            mobileBarCount = effectiveBarCount,
                                            serverSupportsMobileBarCount = wire.payload.serverSupportsMobileBarCount,
                                            confirmedMobileBarCount = effectiveBarCount,
                                        ),
                                    loadedAtMs = now,
                                ),
                                effect = if (emitEffect) SharedRailPlacesEffect.Conflict(wire.traceId) else mutableState.value.effect,
                            )
                            RailPlacesSaveOutcome.Conflict
                        }
                        is MobilePlacesSaveWireResult.Failed -> {
                            logLine = "mobile_places_save_result serverId=$serverId outcome=failed code=${wire.error.code}"
                            if (gen == (saveGenerationByServer[serverId] ?: 0L)) {
                                val latest = mutableState.value.byServer[serverId] ?: initialEntry
                                val rollbackBarCount =
                                    if (latest.snapshot.serverSupportsMobileBarCount) {
                                        latest.snapshot.confirmedMobileBarCount
                                    } else {
                                        null
                                    }
                                updateServerEntryLocked(
                                    serverId,
                                    latest.copy(
                                        snapshot =
                                            latest.snapshot.copy(
                                                mobilePlaces = initialEntry.snapshot.mobilePlaces,
                                                mobileBarCount = rollbackBarCount,
                                            ),
                                    ),
                                    effect = if (emitEffect) SharedRailPlacesEffect.SaveFailed(wire.error.traceId) else mutableState.value.effect,
                                )
                            }
                            RailPlacesSaveOutcome.Failed
                        }
                    }
                }
            logLine?.let(logger)
            outcome
        }
    }

    private fun updateServerEntryLocked(
        serverId: String,
        entry: ServerMobilePlacesEntry,
        effect: SharedRailPlacesEffect? = mutableState.value.effect,
    ) {
        val current = mutableState.value
        mutableState.value =
            current.copy(
                byServer = current.byServer + (serverId to entry),
                effect = effect,
            )
    }
}

private fun JsonObject.strictMobileStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.strictMobileNonNegativeIntOrNull(key: String): Int? {
    val primitive = (this[key] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val intValue = primitive.intOrNull ?: return null
    return intValue.takeIf { it >= 0 && primitive.content == intValue.toString() }
}
