package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.core.raftSha256Hex
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** How long a Marketplace read stands in for a new one (web `MARKETPLACE_RECORDS_REUSE_MS`). */
@RaftCoreInternalApi const val MARKETPLACE_RECORDS_REUSE_MS: Long = 60_000L

/** Scopes an app may request when it declares none (slock `RAFT_OAUTH_DEFAULT_ALLOWED_SCOPES`). */
@RaftCoreInternalApi val RAFT_OAUTH_DEFAULT_ALLOWED_SCOPES: List<String> = listOf("openid", "profile", "identity")

/**
 * The scopes an app may request: its explicit allowed scopes, or the defaults when it declares none
 * (slock `effectiveAllowedOAuthScopes`).
 */
@RaftCoreInternalApi fun effectiveAllowedOAuthScopes(allowedScopes: List<String>?): List<String> =
    if (!allowedScopes.isNullOrEmpty()) allowedScopes.toList() else RAFT_OAUTH_DEFAULT_ALLOWED_SCOPES

private const val INERT_TEXT_MAX_LENGTH = 4_000
private val INERT_AGENT_MARKUP = Regex("</?(?:result|preview|match)\\b[^>]*>|<omit\\s*/>", RegexOption.IGNORE_CASE)
private val INERT_WHITESPACE = Regex("\\s+")

/**
 * Canonical inert rendering for an App's one-line display name (slock `renderThirdPartyInertText`
 * for `field: "app_name"`): bounded length, single-line whitespace folding (stripping format chars
 * and turning control chars into spaces), and escaping agent-markup literals.
 */
@RaftCoreInternalApi fun renderThirdPartyInertAppName(value: String): String {
    val clamped = if (value.length <= INERT_TEXT_MAX_LENGTH) value else value.take(INERT_TEXT_MAX_LENGTH) + "\n[truncated]"
    val folded =
        buildString(clamped.length) {
            clamped.forEach { char ->
                when (char.category) {
                    CharCategory.FORMAT -> Unit
                    CharCategory.CONTROL -> append(' ')
                    else -> append(char)
                }
            }
        }.replace(INERT_WHITESPACE, " ").trim()
    return INERT_AGENT_MARKUP.replace(folded) { match ->
        match.value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}

/**
 * An App's Marketplace record from `GET integrations/marketplace`, holding the authoritative fields
 * shown and compared by `ThreadInstallAppActionDialog` (web `InstallAppCardDialog`, slock #13189 /
 * #13217, Q1 Tenny 6cad605e). What the admin consents to comes from this record, never from card
 * fields.
 */
@RaftCoreInternalApi data class MarketplaceInstallRecord(
    val id: String,
    /** Public service key (wire `clientId`). */
    val clientKey: String,
    /** Publisher raw name (used to compute [rawNameSha256] and prompt-text lines). */
    val rawName: String,
    /** Escaped one-line display name shown in the dialog. */
    val displayName: String,
    /** Lowercase hex SHA-256 of [rawName], matching the card's `clientNameSha256`. */
    val rawNameSha256: String,
    val scopes: List<String>,
    val groups: List<String>,
    val promptTextRevisionId: String? = null,
    val promptText: ThreadActionCardInstallText? = null,
    /** Still installable via an install card: public third_party_global Marketplace App. */
    val installable: Boolean = true,
)

@Serializable
private data class WireMarketplaceInstallRecord(
    val id: String,
    val clientId: String,
    val appType: String = "server_local",
    val publishStatus: String = "private",
    val humanMarketplaceVisible: Boolean = false,
    val name: String,
    val description: String? = null,
    val whenToUse: String? = null,
    val allowedScopes: List<String>? = null,
    val appNotificationGroups: List<String>? = null,
    val promptTextRevisionId: String? = null,
)

private val marketplaceInstallJson = Json { ignoreUnknownKeys = true }

/** Parses `GET integrations/marketplace` JSON into [MarketplaceInstallRecord]s; null if malformed. */
@RaftCoreInternalApi fun parseMarketplaceInstallRecords(bodyText: String): List<MarketplaceInstallRecord>? =
    runCatching {
        marketplaceInstallJson
            .decodeFromString(ListSerializer(WireMarketplaceInstallRecord.serializer()), bodyText)
            .map { wire ->
                val revisionId = wire.promptTextRevisionId?.trim()?.takeIf { it.isNotEmpty() }
                val installable =
                    wire.appType == "third_party_global" &&
                        wire.humanMarketplaceVisible &&
                        (wire.publishStatus == "published" || wire.publishStatus == "unpublish_requested")
                MarketplaceInstallRecord(
                    id = wire.id,
                    clientKey = wire.clientId,
                    rawName = wire.name,
                    displayName = renderThirdPartyInertAppName(wire.name),
                    rawNameSha256 = raftSha256Hex(wire.name.encodeToByteArray()).lowercase(),
                    scopes = effectiveAllowedOAuthScopes(wire.allowedScopes),
                    groups = wire.appNotificationGroups.orEmpty(),
                    promptTextRevisionId = revisionId,
                    promptText =
                        revisionId?.let {
                            ThreadActionCardInstallText(
                                name = wire.name,
                                description = wire.description,
                                whenToUse = wire.whenToUse,
                            )
                        },
                    installable = installable,
                )
            }
    }.getOrNull()

/**
 * Per-server 60-second cache of `GET integrations/marketplace` records (web
 * `packages/web/src/lib/marketplaceRecords.ts`, slock #13189 / #13217):
 * - reuses a recent successful read (<= [reuseMs]) or coalesces an in-flight read;
 * - `fresh = true` forces a new server read (Retry);
 * - failures are never kept so the next open or Retry asks again;
 * - [forget] / [forgetAll] invalidates stale entries when a card mismatch or 409 occurs.
 */
@RaftCoreInternalApi class RaftMarketplaceRecordsCache(
    private val reuseMs: Long = MARKETPLACE_RECORDS_REUSE_MS,
    private val nowMillis: () -> Long = ::defaultNowMillis,
) {
    private val lock = SynchronizedObject()

    private class Entry(
        val atMillis: Long,
        val deferred: CompletableDeferred<DataResult<List<MarketplaceInstallRecord>>>,
    )

    private val entriesByServer = mutableMapOf<String, Entry>()

    suspend fun read(
        serverKey: String,
        fresh: Boolean = false,
        fetch: suspend () -> DataResult<List<MarketplaceInstallRecord>>,
    ): DataResult<List<MarketplaceInstallRecord>> {
        val now = nowMillis()
        var ownerEntry: Entry? = null
        val sharedDeferred =
            synchronized(lock) {
                val kept = entriesByServer[serverKey]
                if (!fresh && kept != null && (now - kept.atMillis) < reuseMs) {
                    kept.deferred
                } else {
                    val created = Entry(now, CompletableDeferred())
                    entriesByServer[serverKey] = created
                    ownerEntry = created
                    created.deferred
                }
            }
        val owned = ownerEntry ?: return sharedDeferred.await()
        return try {
            val result = fetch()
            if (result !is DataResult.Content) {
                synchronized(lock) {
                    if (entriesByServer[serverKey] === owned) entriesByServer.remove(serverKey)
                }
            }
            owned.deferred.complete(result)
            result
        } catch (t: Throwable) {
            synchronized(lock) {
                if (entriesByServer[serverKey] === owned) entriesByServer.remove(serverKey)
            }
            owned.deferred.completeExceptionally(t)
            throw t
        }
    }

    fun forget(serverKey: String) {
        synchronized(lock) { entriesByServer.remove(serverKey) }
    }

    fun forgetAll() {
        synchronized(lock) { entriesByServer.clear() }
    }
}

/** Process-wide shared cache matching web `lib/marketplaceRecords.ts` `byServer`. */
@RaftCoreInternalApi object SharedMarketplaceRecordsCache {
    val instance: RaftMarketplaceRecordsCache = RaftMarketplaceRecordsCache()
}

/** Reads `GET integrations/marketplace` for [serverIdOverride] through [cache]. */
@RaftCoreInternalApi class NetworkMarketplaceInstallRecordDataSource(
    private val networkClient: RaftNetworkClient,
    private val cache: RaftMarketplaceRecordsCache = SharedMarketplaceRecordsCache.instance,
) {
    suspend fun loadRecord(
        clientId: String,
        serverIdOverride: String? = null,
        fresh: Boolean = false,
    ): DataResult<MarketplaceInstallRecord?> {
        val trimmedId = clientId.trim()
        if (trimmedId.isEmpty()) return DataResult.Content(null)
        val serverKey = serverIdOverride?.trim().orEmpty()
        val listResult =
            cache.read(serverKey = serverKey, fresh = fresh) {
                fetchMarketplaceList(serverIdOverride?.trim()?.takeIf { it.isNotEmpty() })
            }
        return when (listResult) {
            is DataResult.Content -> DataResult.Content(listResult.data.firstOrNull { it.id == trimmedId })
            is DataResult.Empty -> listResult
            is DataResult.Error -> listResult
            is DataResult.NoPermission -> listResult
        }
    }

    fun forget(serverIdOverride: String? = null) {
        val serverKey = serverIdOverride?.trim()
        if (serverKey.isNullOrEmpty()) {
            cache.forgetAll()
        } else {
            cache.forget(serverKey)
        }
    }

    private suspend fun fetchMarketplaceList(serverIdOverride: String?): DataResult<List<MarketplaceInstallRecord>> {
        val response =
            try {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "integrations/marketplace",
                    serverIdOverride = serverIdOverride?.let(::ServerId),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                return DataResult.Error(ScreenError(code = "marketplace_load_failed", retryable = true))
            }
        if (response.code == 401) {
            return DataResult.NoPermission(
                PermissionBlocker(
                    code = "auth_required",
                    requiredCapability = "auth_session",
                    traceId = response.traceId,
                )
            )
        }
        if (response.code == 403) {
            return DataResult.NoPermission(
                PermissionBlocker(
                    code = "forbidden",
                    traceId = response.traceId,
                )
            )
        }
        if (!response.isSuccessful) {
            return DataResult.Error(
                ScreenError(
                    code = "marketplace_http_${response.code}",
                    retryable = response.code >= 500 || response.code == 429,
                    traceId = response.traceId,
                )
            )
        }
        val parsed = response.bodyText?.let(::parseMarketplaceInstallRecords)
            ?: return DataResult.Error(ScreenError(code = "marketplace_malformed", retryable = true, traceId = response.traceId))
        return DataResult.Content(parsed)
    }
}
