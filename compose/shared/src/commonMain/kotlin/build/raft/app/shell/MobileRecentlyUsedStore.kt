package build.raft.app.shell

import build.raft.app.RaftAppEntryRequest
import build.raft.app.RaftInstalledAppOriginMatch
import build.raft.app.data.RaftLastCountsPersistStorage
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.artifactCanonicalId
import build.raft.app.data.defaultNowMillis
import build.raft.app.get
import build.raft.app.raftAppEntryOriginOf
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Maximum number of recently opened Artifact / Raft App / Link entries kept per account × server. */
const val MOBILE_RECENTLY_USED_MAX_ENTRIES: Int = 10

/** Maximum number of recently used rows shown without vertical scrolling in the phone Server Tab Popover. */
const val MOBILE_RECENTLY_USED_VISIBLE_ROWS: Int = 4

/** Lists every persisted recently-used scope written to [SharedPreferenceStore]. */
internal const val MOBILE_RECENTLY_USED_INDEX_KEY: String = "mobileRecentlyUsed:v1:index"

private const val MOBILE_RECENTLY_USED_VERSION: Int = 1
private const val MOBILE_RECENTLY_USED_MAX_SERVERS: Int = 64
private const val MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX: String = "artifact:"
private const val MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX: String = "link:"
private const val MOBILE_RECENTLY_USED_LINK_MAX_URL_LENGTH: Int = 8192
private const val MOBILE_RECENTLY_USED_LINK_TITLE_MAX_PATH_LENGTH: Int = 36
private val MOBILE_RECENTLY_USED_PT_UUID_REGEX =
    Regex("^[pP][tT]_[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val MOBILE_RECENTLY_USED_APP_UUID_REGEX =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
private val ARTIFACT_RECENTLY_USED_PLACEHOLDER_TITLES: Set<String> =
    setOf(
        "untitled",
        "untitled artifact",
        "artifacts",
    )

private fun isOriginFallbackAppClientId(normalizedClientId: String): Boolean =
    normalizedClientId.startsWith("https://") || normalizedClientId.startsWith("http://")

private data class ParsedMobileRecentlyUsedLinkUrl(
    val scheme: String,
    val host: String,
    val port: Int?,
    val rawPath: String,
    val query: String?,
    val fragment: String?,
) {
    val origin: String
        get() = if (port == null) "$scheme://$host" else "$scheme://$host:$port"

    val normalizedPath: String
        get() =
            when {
                rawPath.isEmpty() || rawPath == "/" -> if (query == null) "" else "/"
                else -> rawPath
            }

    val canonicalUrl: String
        get() =
            buildString {
                append(origin)
                append(normalizedPath)
                if (query != null) append('?').append(query)
                if (fragment != null) append('#').append(fragment)
            }

    val canonicalKey: String
        get() =
            buildString {
                append(origin)
                append(normalizedPath)
                if (query != null) append('?').append(query)
            }
}

private fun parseMobileRecentlyUsedLinkUrl(raw: String): ParsedMobileRecentlyUsedLinkUrl? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > MOBILE_RECENTLY_USED_LINK_MAX_URL_LENGTH) return null
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f || it == '\\' }) return null
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null

    var rest = trimmed.substring(schemeEnd + 3)
    val fragment =
        if ('#' in rest) {
            rest.substringAfter('#').also { rest = rest.substringBefore('#') }
        } else {
            null
        }
    val query =
        if ('?' in rest) {
            rest.substringAfter('?').also { rest = rest.substringBefore('?') }
        } else {
            null
        }
    val pathStart = rest.indexOf('/')
    val authority = if (pathStart < 0) rest else rest.substring(0, pathStart)
    val rawPath = if (pathStart < 0) "" else rest.substring(pathStart)
    if (authority.isEmpty() || '@' in authority) return null

    val host: String
    val portText: String?
    if (authority.startsWith('[')) {
        val close = authority.indexOf(']')
        if (close <= 1) return null
        val literal = authority.substring(1, close)
        val literalIsValid =
            ':' in literal &&
                literal.all { char ->
                    char == ':' || char == '.' || char.isDigit() || char.lowercaseChar() in 'a'..'f'
                }
        if (!literalIsValid) return null
        host = "[${literal.lowercase()}]"
        val remainder = authority.substring(close + 1)
        portText =
            when {
                remainder.isEmpty() -> null
                remainder.startsWith(':') -> remainder.substring(1)
                else -> return null
            }
    } else {
        if ('[' in authority || ']' in authority) return null
        if (authority.count { it == ':' } > 1) return null
        val colonIndex = authority.indexOf(':')
        val rawHost = if (colonIndex < 0) authority else authority.substring(0, colonIndex)
        portText = if (colonIndex < 0) null else authority.substring(colonIndex + 1)
        val lowerHost = rawHost.lowercase()
        if (
            lowerHost.isEmpty() ||
            lowerHost.startsWith('.') ||
            ".." in lowerHost ||
            lowerHost.all { it == '.' }
        ) {
            return null
        }
        host = lowerHost
    }

    val parsedPort =
        if (portText == null) {
            null
        } else {
            if (portText.isEmpty() || !portText.all(Char::isDigit)) return null
            portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        }
    val defaultPort = if (scheme == "https") 443 else 80
    val normalizedPort = parsedPort?.takeUnless { it == defaultPort }
    return ParsedMobileRecentlyUsedLinkUrl(
        scheme = scheme,
        host = host,
        port = normalizedPort,
        rawPath = rawPath,
        query = query,
        fragment = fragment,
    )
}

/**
 * Canonicalizes an external `http`/`https` link URL for [MobileRecentlyUsedStore]: accepts only
 * valid `http://` or `https://` URLs with a non-empty host (rejecting `javascript:`, `data:`,
 * `file:`, `mailto:`, `raft:`, credentials, and malformed URLs), lowercases scheme and host, drops
 * default ports, strips trailing `/` on a bare origin path, and preserves path, query, and fragment.
 */
internal fun normalizeMobileRecentlyUsedLinkUrl(raw: String): String? =
    parseMobileRecentlyUsedLinkUrl(raw)?.canonicalUrl

/**
 * Canonical dedupe key for an external link in [MobileRecentlyUsedStore]: lowercased scheme + host,
 * non-default port, stripped trailing `/` on bare origin, preserved path & query, fragment stripped.
 */
internal fun normalizeMobileRecentlyUsedLinkKey(url: String): String =
    parseMobileRecentlyUsedLinkUrl(url)?.canonicalKey ?: url.trim()

/**
 * Fallback display title for a [MobileRecentlyUsedEntry.Link] when no explicit title was provided:
 * host without leading `www.` (plus non-default port if any), followed by a shortened non-root path
 * (e.g. `github.com/botiverse/mobile` or `docs.raft.build`).
 */
internal fun defaultMobileRecentlyUsedLinkTitle(url: String): String {
    val parsed = parseMobileRecentlyUsedLinkUrl(url) ?: return url.trim()
    val cleanHost =
        if (parsed.host.startsWith("www.") && parsed.host.indexOf('.', startIndex = 4) > 0) {
            parsed.host.removePrefix("www.")
        } else {
            parsed.host
        }
    val hostWithPort = if (parsed.port == null) cleanHost else "$cleanHost:${parsed.port}"
    val trimmedPath = parsed.rawPath.trimEnd('/')
    if (trimmedPath.isEmpty()) return hostWithPort
    val displayPath =
        if (trimmedPath.length > MOBILE_RECENTLY_USED_LINK_TITLE_MAX_PATH_LENGTH) {
            trimmedPath.take(MOBILE_RECENTLY_USED_LINK_TITLE_MAX_PATH_LENGTH - 1).trimEnd('/') + "…"
        } else {
            trimmedPath
        }
    return "$hostWithPort$displayPath"
}

/** Default `<scheme>://<host>[:port]/favicon.ico` URL for a valid `http`/`https` link, or null. */
internal fun defaultMobileRecentlyUsedFaviconUrl(url: String): String? =
    parseMobileRecentlyUsedLinkUrl(url)?.let { "${it.origin}/favicon.ico" }

/**
 * Canonicalizes an Artifact ID for [MobileRecentlyUsedStore]: strips whitespace and any
 * `artifact:` prefix, decodes 22-char Base58 short IDs into canonical `pt_<lowercase-uuid>`
 * via [artifactCanonicalId], and lowercases `pt_<uuid>` variants while keeping fixture IDs intact.
 */
internal fun normalizeMobileRecentlyUsedArtifactId(raw: String): String? {
    val trimmed = raw.trim()
    val stripped =
        if (trimmed.startsWith(MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX, ignoreCase = true)) {
            trimmed.substring(MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX.length).trim()
        } else {
            trimmed
        }
    if (stripped.isEmpty()) return null
    val canonical = artifactCanonicalId(stripped)
    return if (MOBILE_RECENTLY_USED_PT_UUID_REGEX.matches(canonical)) canonical.lowercase() else canonical
}

/**
 * Canonicalizes a Raft App client ID for [MobileRecentlyUsedStore]: strips whitespace and any
 * `app:` prefix and lowercases the ID.
 */
internal fun normalizeMobileRecentlyUsedAppClientId(raw: String): String? {
    val trimmed = raw.trim()
    val stripped =
        if (trimmed.startsWith(RaftRailAppPlacePrefix, ignoreCase = true)) {
            trimmed.substring(RaftRailAppPlacePrefix.length).trim()
        } else {
            trimmed
        }
    return stripped.lowercase().takeIf { it.isNotEmpty() }
}

/** Per-account × per-server preference key matching [RaftLastCountsPersistStorage]'s `:user:<id>:server:<id>` scope. */
internal fun mobileRecentlyUsedStorageKey(accountId: String, serverId: String): String =
    "mobileRecentlyUsed:v1:user:$accountId:server:$serverId"

/** Account × server key for [MobileRecentlyUsedStore]. */
data class MobileRecentlyUsedScope(
    val accountId: String,
    val serverId: String,
)

/**
 * One recently opened Artifact, installed Raft App, or external link recorded by
 * [MobileRecentlyUsedStore] for the mobile Server Tab Popover (`#proj-mobile:#329`, `#proj-mobile:#443`).
 */
sealed interface MobileRecentlyUsedEntry {
    /** Canonical dedupe & tab-bar exclusion key (`artifact:<canonicalId>`, `app:<lowercase-clientId>`, or `link:<canonicalKey>`). */
    val placeKey: String

    /** Human-readable title displayed in the Recently used section. */
    val title: String

    data class Artifact(
        val id: String,
        override val title: String,
    ) : MobileRecentlyUsedEntry {
        override val placeKey: String
            get() = "$MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX${normalizeMobileRecentlyUsedArtifactId(id) ?: id.trim()}"
    }

    data class App(
        val clientId: String,
        val name: String,
        val iconUrl: String? = null,
        val homepageUrl: String,
    ) : MobileRecentlyUsedEntry {
        override val placeKey: String
            get() = "$RaftRailAppPlacePrefix${normalizeMobileRecentlyUsedAppClientId(clientId) ?: clientId.trim().lowercase()}"
        override val title: String get() = name
    }

    data class Link(
        val url: String,
        override val title: String,
        val faviconUrl: String? = null,
    ) : MobileRecentlyUsedEntry {
        override val placeKey: String
            get() = "$MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX${normalizeMobileRecentlyUsedLinkKey(url)}"
    }
}

internal fun encodeMobileRecentlyUsedEntries(entries: List<MobileRecentlyUsedEntry>): String =
    buildJsonObject {
        put("v", MOBILE_RECENTLY_USED_VERSION)
        putJsonArray("items") {
            for (entry in entries) {
                add(
                    when (entry) {
                        is MobileRecentlyUsedEntry.Artifact ->
                            buildJsonObject {
                                put("kind", "artifact")
                                put("id", entry.id)
                                put("title", entry.title)
                            }
                        is MobileRecentlyUsedEntry.App ->
                            buildJsonObject {
                                put("kind", "app")
                                put("clientId", entry.clientId)
                                put("name", entry.name)
                                entry.iconUrl?.let { put("iconUrl", it) }
                                put("homepageUrl", entry.homepageUrl)
                            }
                        is MobileRecentlyUsedEntry.Link ->
                            buildJsonObject {
                                put("kind", "link")
                                put("url", entry.url)
                                put("title", entry.title)
                                entry.faviconUrl?.let { put("faviconUrl", it) }
                            }
                    },
                )
            }
        }
    }.toString()

internal fun decodeMobileRecentlyUsedEntries(
    raw: String?,
    maxEntries: Int = MOBILE_RECENTLY_USED_MAX_ENTRIES,
): List<MobileRecentlyUsedEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
    val version = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    val items = root["items"] as? JsonArray
    if (version != MOBILE_RECENTLY_USED_VERSION || items == null) return emptyList()
    val limit = maxEntries.coerceAtLeast(1)
    val decoded = ArrayList<MobileRecentlyUsedEntry>(minOf(items.size, limit))
    val seenKeys = HashSet<String>()
    for (element in items) {
        if (decoded.size >= limit) break
        val obj = element as? JsonObject ?: continue
        val entry =
            when (obj.jsonString("kind")) {
                "artifact" -> {
                    val id = obj.jsonString("id")?.let(::normalizeMobileRecentlyUsedArtifactId) ?: continue
                    val title = obj.jsonString("title")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    MobileRecentlyUsedEntry.Artifact(id = id, title = title)
                }
                "app" -> {
                    val clientId = obj.jsonString("clientId")?.let(::normalizeMobileRecentlyUsedAppClientId) ?: continue
                    val name = obj.jsonString("name")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val homepageUrl = obj.jsonString("homepageUrl")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val iconUrl = obj.jsonString("iconUrl")?.trim()?.takeIf { it.isNotEmpty() }
                    MobileRecentlyUsedEntry.App(
                        clientId = clientId,
                        name = name,
                        iconUrl = iconUrl,
                        homepageUrl = homepageUrl,
                    )
                }
                "link" -> {
                    val url = obj.jsonString("url")?.let(::normalizeMobileRecentlyUsedLinkUrl) ?: continue
                    val title =
                        obj.jsonString("title")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: defaultMobileRecentlyUsedLinkTitle(url)
                    val faviconUrl = obj.jsonString("faviconUrl")?.let(::normalizeMobileRecentlyUsedLinkUrl)
                    MobileRecentlyUsedEntry.Link(
                        url = url,
                        title = title,
                        faviconUrl = faviconUrl,
                    )
                }
                else -> continue
            }
        if (seenKeys.add(entry.placeKey)) {
            decoded += entry
        }
    }
    return decoded
}

private fun JsonObject.jsonString(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/**
 * Pure-Kotlin per-account × per-server recently-used store for mobile navigation (`#proj-mobile:#329`):
 * records up to [MOBILE_RECENTLY_USED_MAX_ENTRIES] (10) most-recently-opened Artifact, Raft App,
 * and external Link entries, deduplicating by kind + canonical key, moving re-opened items to the
 * front, filtering out any place key currently on the tab bar, and persisting across restarts when
 * backed by [SharedPreferenceStore].
 */
class MobileRecentlyUsedStore(
    private val maxEntries: Int = MOBILE_RECENTLY_USED_MAX_ENTRIES,
    preferenceStore: SharedPreferenceStore? = null,
    nowMillis: () -> Long = ::defaultNowMillis,
) {
    private val lock = SynchronizedObject()
    private val loadedScopes = HashSet<MobileRecentlyUsedScope>()
    private val storage: RaftLastCountsPersistStorage? =
        preferenceStore?.let { store ->
            RaftLastCountsPersistStorage(
                store = store,
                indexKey = MOBILE_RECENTLY_USED_INDEX_KEY,
                nowMillis = nowMillis,
                maxAgeMillis = Long.MAX_VALUE,
                maxServersPerUser = MOBILE_RECENTLY_USED_MAX_SERVERS,
            )
        }
    private val mutableState = MutableStateFlow<Map<MobileRecentlyUsedScope, List<MobileRecentlyUsedEntry>>>(emptyMap())
    val state: StateFlow<Map<MobileRecentlyUsedScope, List<MobileRecentlyUsedEntry>>> = mutableState.asStateFlow()

    fun recordArtifact(
        accountId: String?,
        serverId: String?,
        artifactId: String,
        title: String,
    ) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        val normalizedId = normalizeMobileRecentlyUsedArtifactId(artifactId) ?: return
        val normalizedTitle = title.trim().takeIf { it.isNotEmpty() } ?: return
        record(scope, MobileRecentlyUsedEntry.Artifact(id = normalizedId, title = normalizedTitle))
    }

    /**
     * Updates the stored title of an already-recorded Artifact in place (preserving recency order)
     * when a fresher title resolves after the initial open record (`#proj-mobile:#452`). No-op if
     * the Artifact is not currently recorded or already carries the same title.
     */
    fun updateArtifactTitle(
        accountId: String?,
        serverId: String?,
        artifactId: String,
        title: String,
    ) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        val normalizedId = normalizeMobileRecentlyUsedArtifactId(artifactId) ?: return
        val normalizedTitle = title.trim().takeIf { it.isNotEmpty() } ?: return
        val targetPlaceKey = "$MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX$normalizedId"
        synchronized(lock) {
            val existing = ensureLoadedLocked(scope)
            val index = existing.indexOfFirst { it is MobileRecentlyUsedEntry.Artifact && it.placeKey == targetPlaceKey }
            if (index < 0) return
            val current = existing[index] as MobileRecentlyUsedEntry.Artifact
            if (current.title == normalizedTitle && current.id == normalizedId) return
            val updated = existing.toMutableList()
            updated[index] = MobileRecentlyUsedEntry.Artifact(id = normalizedId, title = normalizedTitle)
            mutableState.value = mutableState.value + (scope to updated)
            storage?.let { store ->
                runCatching {
                    store.write(
                        mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId),
                        encodeMobileRecentlyUsedEntries(updated),
                    )
                }
            }
        }
    }

    fun recordApp(
        accountId: String?,
        serverId: String?,
        clientId: String,
        name: String,
        iconUrl: String? = null,
        homepageUrl: String,
    ) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        val normalizedClientId = normalizeMobileRecentlyUsedAppClientId(clientId) ?: return
        val normalizedName = name.trim().takeIf { it.isNotEmpty() } ?: return
        val normalizedHomepageUrl = homepageUrl.trim().takeIf { it.isNotEmpty() } ?: return
        val normalizedIconUrl = iconUrl?.trim()?.takeIf { it.isNotEmpty() }
        val homepageOrigin = parseMobileRecentlyUsedLinkUrl(normalizedHomepageUrl)?.origin
        val incomingIsOriginFallback = isOriginFallbackAppClientId(normalizedClientId)
        val targetPlaceKey = "$RaftRailAppPlacePrefix$normalizedClientId"
        val limit = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            val existing = ensureLoadedLocked(scope)
            val entry =
                if (incomingIsOriginFallback) {
                    val canonicalExisting =
                        existing.firstOrNull { candidate ->
                            candidate is MobileRecentlyUsedEntry.App &&
                                !isOriginFallbackAppClientId(candidate.clientId) &&
                                parseMobileRecentlyUsedLinkUrl(candidate.homepageUrl)?.origin == normalizedClientId
                        } as? MobileRecentlyUsedEntry.App
                    val fallbackExisting =
                        existing.firstOrNull { candidate ->
                            candidate is MobileRecentlyUsedEntry.App && candidate.placeKey == targetPlaceKey
                        } as? MobileRecentlyUsedEntry.App
                    val incomingIsGenericHost =
                        normalizedName.equals(defaultMobileRecentlyUsedLinkTitle(normalizedHomepageUrl), ignoreCase = true)
                    if (canonicalExisting != null) {
                        MobileRecentlyUsedEntry.App(
                            clientId = canonicalExisting.clientId,
                            name = if (incomingIsGenericHost) canonicalExisting.name else normalizedName,
                            iconUrl = normalizedIconUrl ?: canonicalExisting.iconUrl,
                            homepageUrl = canonicalExisting.homepageUrl,
                        )
                    } else {
                        val existingRichName =
                            fallbackExisting?.name?.takeUnless {
                                it.equals(defaultMobileRecentlyUsedLinkTitle(fallbackExisting.homepageUrl), ignoreCase = true)
                            }
                        MobileRecentlyUsedEntry.App(
                            clientId = normalizedClientId,
                            name = if (incomingIsGenericHost && existingRichName != null) existingRichName else normalizedName,
                            iconUrl = normalizedIconUrl ?: fallbackExisting?.iconUrl,
                            homepageUrl = normalizedHomepageUrl,
                        )
                    }
                } else {
                    val previousSame =
                        existing.firstOrNull { candidate ->
                            candidate is MobileRecentlyUsedEntry.App &&
                                (candidate.placeKey == targetPlaceKey ||
                                    (homepageOrigin != null &&
                                        isOriginFallbackAppClientId(candidate.clientId) &&
                                        candidate.clientId == homepageOrigin))
                        } as? MobileRecentlyUsedEntry.App
                    MobileRecentlyUsedEntry.App(
                        clientId = normalizedClientId,
                        name = normalizedName,
                        iconUrl = normalizedIconUrl ?: previousSame?.iconUrl,
                        homepageUrl = normalizedHomepageUrl,
                    )
                }
            val updated =
                (listOf(entry) +
                    existing.filterNot { candidate ->
                        sameEntry(candidate, entry) ||
                            (candidate is MobileRecentlyUsedEntry.App &&
                                isOriginFallbackAppClientId(candidate.clientId) &&
                                (candidate.clientId == normalizedClientId ||
                                    (homepageOrigin != null && candidate.clientId == homepageOrigin)))
                    }).take(limit)
            mutableState.value = mutableState.value + (scope to updated)
            storage?.let { store ->
                runCatching {
                    store.write(
                        mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId),
                        encodeMobileRecentlyUsedEntries(updated),
                    )
                }
            }
        }
    }

    fun recordLink(
        accountId: String?,
        serverId: String?,
        url: String,
        title: String? = null,
        faviconUrl: String? = null,
    ) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        val normalizedUrl = normalizeMobileRecentlyUsedLinkUrl(url) ?: return
        val explicitTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        val explicitFaviconUrl = faviconUrl?.let(::normalizeMobileRecentlyUsedLinkUrl)
        val targetPlaceKey = "$MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX${normalizeMobileRecentlyUsedLinkKey(normalizedUrl)}"
        val limit = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            val existing = ensureLoadedLocked(scope)
            val previous = existing.firstOrNull { it is MobileRecentlyUsedEntry.Link && it.placeKey == targetPlaceKey } as? MobileRecentlyUsedEntry.Link
            val entry =
                MobileRecentlyUsedEntry.Link(
                    url = normalizedUrl,
                    title = explicitTitle ?: previous?.title ?: defaultMobileRecentlyUsedLinkTitle(normalizedUrl),
                    faviconUrl = explicitFaviconUrl ?: previous?.faviconUrl,
                )
            val updated = (listOf(entry) + existing.filterNot { sameEntry(it, entry) }).take(limit)
            mutableState.value = mutableState.value + (scope to updated)
            storage?.let { store ->
                runCatching {
                    store.write(
                        mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId),
                        encodeMobileRecentlyUsedEntries(updated),
                    )
                }
            }
        }
    }

    /**
     * Returns recently opened entries for ([accountId], [serverId]) in most-recent-first order,
     * excluding any entry whose canonical [MobileRecentlyUsedEntry.placeKey] is in [excludedPlaceKeys].
     */
    fun recentItems(
        accountId: String?,
        serverId: String?,
        excludedPlaceKeys: Set<String> = emptySet(),
    ): List<MobileRecentlyUsedEntry> {
        val scope = scopeOrNull(accountId, serverId) ?: return emptyList()
        val entries = synchronized(lock) { ensureLoadedLocked(scope) }
        if (entries.isEmpty() || excludedPlaceKeys.isEmpty()) return entries
        val normalizedExcluded = excludedPlaceKeys.mapTo(hashSetOf(), ::normalizeExcludedPlaceKey)
        return entries.filter { entry -> normalizeExcludedPlaceKey(entry.placeKey) !in normalizedExcluded }
    }

    fun clearServer(accountId: String?, serverId: String?) {
        val scope = scopeOrNull(accountId, serverId) ?: return
        synchronized(lock) {
            loadedScopes -= scope
            val current = mutableState.value
            if (scope in current) mutableState.value = current - scope
            storage?.let { store ->
                runCatching { store.remove(mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId)) }
            }
        }
    }

    /** Drops persisted and in-memory entries when access to [serverId] is lost (for [accountId], or all accounts if null). */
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

    /** Clears in-memory cache on sign-out while keeping account-scoped entries on disk (owner decision 2026-10-27). */
    fun clearMemory() {
        synchronized(lock) {
            loadedScopes.clear()
            mutableState.value = emptyMap()
        }
    }

    fun clearAccount(accountId: String?) {
        val normalizedAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val matching = (loadedScopes + mutableState.value.keys).filter { it.accountId == normalizedAccount }
            loadedScopes.removeAll { it.accountId == normalizedAccount }
            mutableState.value = mutableState.value.filterKeys { it.accountId != normalizedAccount }
            storage?.let { store ->
                matching.forEach { scope ->
                    runCatching { store.remove(mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId)) }
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            val existingScopes = (loadedScopes + mutableState.value.keys).toList()
            loadedScopes.clear()
            mutableState.value = emptyMap()
            storage?.let { store ->
                existingScopes.forEach { scope ->
                    runCatching { store.remove(mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId)) }
                }
            }
        }
    }

    private fun record(scope: MobileRecentlyUsedScope, entry: MobileRecentlyUsedEntry) {
        val limit = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            val existing = ensureLoadedLocked(scope)
            val updated = (listOf(entry) + existing.filterNot { sameEntry(it, entry) }).take(limit)
            mutableState.value = mutableState.value + (scope to updated)
            storage?.let { store ->
                runCatching {
                    store.write(
                        mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId),
                        encodeMobileRecentlyUsedEntries(updated),
                    )
                }
            }
        }
    }

    private fun ensureLoadedLocked(scope: MobileRecentlyUsedScope): List<MobileRecentlyUsedEntry> {
        if (scope in loadedScopes) return mutableState.value[scope].orEmpty()
        loadedScopes += scope
        val store = storage ?: return mutableState.value[scope].orEmpty()
        val decoded =
            runCatching {
                decodeMobileRecentlyUsedEntries(
                    raw = store.read(mobileRecentlyUsedStorageKey(scope.accountId, scope.serverId)),
                    maxEntries = maxEntries.coerceAtLeast(1),
                )
            }.getOrDefault(emptyList())
        if (decoded.isNotEmpty()) {
            mutableState.value = mutableState.value + (scope to decoded)
        }
        return decoded
    }

    private fun sameEntry(a: MobileRecentlyUsedEntry, b: MobileRecentlyUsedEntry): Boolean =
        when {
            a is MobileRecentlyUsedEntry.Artifact && b is MobileRecentlyUsedEntry.Artifact -> a.placeKey == b.placeKey
            a is MobileRecentlyUsedEntry.App && b is MobileRecentlyUsedEntry.App -> a.placeKey == b.placeKey
            a is MobileRecentlyUsedEntry.Link && b is MobileRecentlyUsedEntry.Link -> a.placeKey == b.placeKey
            else -> false
        }

    private fun scopeOrNull(accountId: String?, serverId: String?): MobileRecentlyUsedScope? {
        val normalizedAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalizedServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return MobileRecentlyUsedScope(accountId = normalizedAccount, serverId = normalizedServer)
    }

    private fun normalizeExcludedPlaceKey(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith(RaftRailAppPlacePrefix, ignoreCase = true) ->
                normalizeMobileRecentlyUsedAppClientId(trimmed)?.let { "$RaftRailAppPlacePrefix$it" } ?: trimmed.lowercase()
            trimmed.startsWith(MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX, ignoreCase = true) ->
                normalizeMobileRecentlyUsedArtifactId(trimmed)?.let { "$MOBILE_RECENTLY_USED_ARTIFACT_PLACE_PREFIX$it" } ?: trimmed
            trimmed.startsWith(MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX, ignoreCase = true) -> {
                val rawUrl = trimmed.substring(MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX.length).trim()
                "$MOBILE_RECENTLY_USED_LINK_PLACE_PREFIX${normalizeMobileRecentlyUsedLinkKey(rawUrl)}"
            }
            else -> trimmed
        }
    }
}

/**
 * Picks the canonical App client ID from [candidates]: prefers the first canonical UUID (matching
 * `placeableApps[].clientId` / `app:<uuid>`), else the first non-blank normalized ID, or null.
 */
internal fun pickCanonicalInstalledAppClientId(vararg candidates: String?): String? {
    var firstNonBlank: String? = null
    for (candidate in candidates) {
        val normalized = candidate?.let(::normalizeMobileRecentlyUsedAppClientId) ?: continue
        if (MOBILE_RECENTLY_USED_APP_UUID_REGEX.matches(normalized)) return normalized
        if (firstNonBlank == null) firstNonBlank = normalized
    }
    return firstNonBlank
}

/**
 * Records an installed Raft App opened from any entry point (chat link, App link card,
 * Settings › Apps, More/Rail grid, or cross-App navigation) into [store] (`#proj-mobile:#452`).
 *
 * Resolves canonical metadata (`clientId`, `name`, `iconUrl`, `homepageUrl`) from [placeApp]
 * (server `placeableApps`), [request], and [cachedMatch], falling back cleanly to `scopeOrigin`
 * and host title so opens matched only by origin (e.g. `GET integrations/app-origins`) are still
 * recorded and deduplicate with canonical `clientId` opens from More/Rail.
 */
internal fun recordOpenedInstalledAppRecentlyUsed(
    store: MobileRecentlyUsedStore,
    accountId: String?,
    serverId: String?,
    url: String,
    request: RaftAppEntryRequest,
    placeApp: RaftRailPlaceApp? = null,
    cachedMatch: RaftInstalledAppOriginMatch? = null,
): Boolean {
    val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val cleanServerId = (request.preferredServerId ?: serverId)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val scopeOrigin =
        raftAppEntryOriginOf(request.scopeOrigin)?.takeIf { it == request.scopeOrigin }
            ?: raftAppEntryOriginOf(url)
            ?: return false
    val matchedPlaceApp = placeApp?.takeIf { raftAppEntryOriginOf(it.homepageUrl) == scopeOrigin }
    val matchedCache = cachedMatch?.takeIf { it.origin == scopeOrigin }
    val homepageUrl =
        matchedPlaceApp?.homepageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.appHomepageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: matchedCache?.homepageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: scopeOrigin
    val clientId =
        pickCanonicalInstalledAppClientId(
            matchedPlaceApp?.clientId,
            request.appClientId,
            matchedCache?.clientId,
        ) ?: scopeOrigin
    val name =
        matchedPlaceApp?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.appName?.trim()?.takeIf { it.isNotEmpty() }
            ?: matchedCache?.appName?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultMobileRecentlyUsedLinkTitle(homepageUrl)
    val iconUrl =
        matchedPlaceApp?.iconUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.appLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: matchedCache?.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
    store.recordApp(
        accountId = cleanAccountId,
        serverId = cleanServerId,
        clientId = clientId,
        name = name,
        iconUrl = iconUrl,
        homepageUrl = homepageUrl,
    )
    return true
}

/**
 * Returns a clean real Artifact title suitable for [MobileRecentlyUsedStore.recordArtifact], or
 * null when [rawTitle] is blank or a fallback placeholder (`"Untitled"`, `"Untitled Artifact"`,
 * `"Artifacts"`, or a localized label in [placeholderTitles]).
 */
internal fun sanitizeArtifactRecentlyUsedTitle(
    rawTitle: String?,
    placeholderTitles: Collection<String> = emptyList(),
): String? {
    val trimmed = rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.lowercase() in ARTIFACT_RECENTLY_USED_PLACEHOLDER_TITLES) return null
    for (placeholder in placeholderTitles) {
        val cleanPlaceholder = placeholder.trim()
        if (cleanPlaceholder.isNotEmpty() && trimmed.equals(cleanPlaceholder, ignoreCase = true)) {
            return null
        }
    }
    return trimmed
}

/**
 * Tracks Artifact opens recorded into [MobileRecentlyUsedStore] within one Artifact viewer
 * session (`#proj-mobile:#452`):
 * - Records the active `(accountId, serverId, canonicalArtifactId)` once when its first real
 *   non-placeholder title becomes known (whether immediately from header/cache or late from
 *   summary metadata).
 * - Prevents recomposition or summary-refresh double-bumps while the same Artifact stays shown,
 *   updating its stored title in place if a newer non-placeholder title resolves later.
 * - Switching to a different Artifact in place (viewer title menu) records that new Artifact once
 *   its real title resolves.
 */
internal class RaftArtifactRecentlyUsedSessionRecorder {
    private data class ActiveArtifactKey(
        val accountId: String,
        val serverId: String,
        val canonicalArtifactId: String,
    )

    private var activeKey: ActiveArtifactKey? = null
    private var activeTitle: String? = null

    fun observeTitle(
        store: MobileRecentlyUsedStore,
        accountId: String?,
        serverId: String?,
        artifactId: String,
        rawTitle: String?,
        placeholderTitles: Collection<String> = emptyList(),
    ): Boolean {
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val canonicalId = normalizeMobileRecentlyUsedArtifactId(artifactId) ?: return false
        val cleanTitle = sanitizeArtifactRecentlyUsedTitle(rawTitle, placeholderTitles) ?: return false
        val key = ActiveArtifactKey(cleanAccount, cleanServer, canonicalId)
        if (activeKey != key) {
            store.recordArtifact(
                accountId = cleanAccount,
                serverId = cleanServer,
                artifactId = canonicalId,
                title = cleanTitle,
            )
            activeKey = key
            activeTitle = cleanTitle
            return true
        }
        if (activeTitle != cleanTitle) {
            store.updateArtifactTitle(
                accountId = cleanAccount,
                serverId = cleanServer,
                artifactId = canonicalId,
                title = cleanTitle,
            )
            activeTitle = cleanTitle
            return true
        }
        return false
    }
}
