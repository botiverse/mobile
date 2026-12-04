package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY: String = "serverFeatureFlagLastKnown.v1"

/**
 * Persisted `GET /api/client-config` ETag + sparse snapshot cache, keyed strictly by
 * `(environmentId, accountId, serverId, appBuild)`.
 *
 * Unlike [SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY], entries here are **NEVER** read before
 * online verification: they are used solely to supply `If-None-Match` on `GET /api/client-config`
 * and to hydrate the in-memory snapshot when the server actively confirms `304 Not Modified`.
 */
const val SERVER_FEATURE_FLAG_CLIENT_CONFIG_CACHE_STORAGE_KEY: String = "serverFeatureFlagClientConfigCache.v1"

/**
 * Flags whose last server evaluation is kept on disk so a cold start WITHOUT network still gates the
 * same way the last online session did (task #1133). A cold start reads their last value until the
 * evaluation lands (or fails); every other flag keeps the defaults-off-until-evaluated contract.
 * - `mobile_activity_inplace_v1` (#triage:#244): the Activity list and its
 *   badge read by one rule from the first frame, not by today's off path until the evaluation lands
 *   and then by the flag's (the first load's rows and badge counted one way, the live patches after
 *   it the other).
 * - `mobile_web_container_v1` (dm:@artin:#6): persisted across cold restarts so Android's
 *   first-frame off-main-thread `WebViewCompat.startUpWebView` warmup and offline cold opens
 *   follow the last server evaluation instead of defaulting off before network lands.
 */
val SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS: Set<String> =
    setOf(
        MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY,
        MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY,
        MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY,
        MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY,
    )

/** The auth binding a last-known value belongs to. Token rotation does not change it. */
data class ServerFeatureFlagLastKnownBinding(
    val environmentId: String,
    val accountId: String,
)

/** Drops the auth generation on purpose: a token refresh must keep reading the same stored value. */
@RaftCoreInternalApi fun ProcessPresenceAuthContext.toServerFeatureFlagLastKnownBinding(): ServerFeatureFlagLastKnownBinding =
    ServerFeatureFlagLastKnownBinding(environmentId = environmentId, accountId = accountId)

@RaftCoreInternalApi data class ServerFeatureFlagLastKnownScope(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
)

@Serializable
private data class PersistedServerFeatureFlagLastKnown(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val values: Map<String, Boolean>,
    val variants: Map<String, String> = emptyMap(),
)

@Serializable
private data class PersistedServerFeatureFlagLastKnownDocument(
    val version: Int = 1,
    val entries: List<PersistedServerFeatureFlagLastKnown> = emptyList(),
)

/**
 * Cached sparse `GET /api/client-config` payload paired with its `ETag` for conditional `304`
 * revalidation. Never surfaced to offline callers before the server confirms `304 Not Modified`.
 */
@RaftCoreInternalApi data class CachedClientConfigSnapshot(
    val etag: String,
    val flags: Map<String, Boolean>,
    val variants: Map<String, String> = emptyMap(),
    val traceSample: Map<String, Double> = emptyMap(),
)

@Serializable
private data class PersistedClientConfigEntry(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val appBuild: String,
    val etag: String,
    val flags: Map<String, Boolean> = emptyMap(),
    val variants: Map<String, String> = emptyMap(),
    val traceSample: Map<String, Double> = emptyMap(),
)

@Serializable
private data class PersistedClientConfigDocument(
    val version: Int = 1,
    val entries: List<PersistedClientConfigEntry> = emptyList(),
)

/**
 * Durable last-known evaluation per (environment, account, server).
 *
 * - Written only from an accepted online evaluation, and only if the binding that issued the request is
 *   still the current one when the result lands; entries of any other (environment, account) are dropped
 *   on that write, so a switched-away account never leaves values behind for the next one to read.
 * - Read only when no online evaluation exists in this process yet — a fresh evaluation always wins,
 *   including a server-side kill (the next online evaluate overwrites the stored value with false).
 * - [clearAll] runs on auth clear (logout / auth loss).
 */
class ServerFeatureFlagLastKnownStore(
    private val store: SharedPreferenceStore,
    private val currentBinding: () -> ServerFeatureFlagLastKnownBinding?,
    val keys: Set<String> = SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS,
) {
    private val lock = SynchronizedObject()

    @Volatile
    private var cached: List<PersistedServerFeatureFlagLastKnown>? = null

    @Volatile
    private var cachedClientConfig: List<PersistedClientConfigEntry>? = null

    @RaftCoreInternalApi fun scopeFor(serverId: ServerId): ServerFeatureFlagLastKnownScope? {
        val binding = currentBinding() ?: return null
        val environment = binding.environmentId.trim().trimEnd('/').takeIf { it.isNotBlank() } ?: return null
        val account = binding.accountId.trim().takeIf { it.isNotBlank() } ?: return null
        val server = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
        return ServerFeatureFlagLastKnownScope(environment, account, server)
    }

    /** The stored value of [key] for the CURRENT binding, or null when nothing is stored for it. */
    fun read(serverId: ServerId, key: String): Boolean? {
        if (key !in keys) return null
        val scope = scopeFor(serverId) ?: return null
        return entries().firstOrNull { it.matches(scope) }?.values?.get(key)
    }

    /** The stored variant of [key] for the CURRENT binding, or null when nothing is stored for it. */
    fun readVariant(serverId: ServerId, key: String): String? {
        if (key !in keys) return null
        val scope = scopeFor(serverId) ?: return null
        return entries().firstOrNull { it.matches(scope) }?.variants?.get(key)
    }

    /**
     * Stores [values] and [variants] for [scope] if [scope] is still the current binding for its server.
     * Returns false (and writes nothing) when the binding changed while the evaluation was in flight.
     */
    @RaftCoreInternalApi fun writeIfCurrent(
        scope: ServerFeatureFlagLastKnownScope,
        values: Map<String, Boolean>,
        variants: Map<String, String> = emptyMap(),
    ): Boolean {
        val persisted = values.filterKeys { it in keys }
        if (persisted.isEmpty()) return false
        val persistedVariants =
            variants
                .filterKeys { it in keys }
                .mapValues { (_, value) -> value.trim() }
                .filterValues { it.isNotEmpty() }
        return synchronized(lock) {
            if (scopeFor(ServerId(scope.serverId)) != scope) return@synchronized false
            val replacement =
                PersistedServerFeatureFlagLastKnown(
                    environmentId = scope.environmentId,
                    accountId = scope.accountId,
                    serverId = scope.serverId,
                    values = persisted,
                    variants = persistedVariants,
                )
            val next =
                entries().filter { entry ->
                    entry.environmentId == scope.environmentId &&
                        entry.accountId == scope.accountId &&
                        entry.serverId != scope.serverId
                } + replacement
            store.putString(
                SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY,
                lastKnownJson.encodeToString(PersistedServerFeatureFlagLastKnownDocument(entries = next)),
            )
            cached = next
            true
        }
    }

    /**
     * Reads the persisted `(etag, sparse snapshot)` entry for `(scope, appBuild)`, or `null` when
     * absent or belonging to another `(environment, account, server, appBuild)`.
     *
     * Used exclusively for conditional `If-None-Match` requests and `304 Not Modified` hydration;
     * callers must never surface this cache before online server confirmation.
     */
    @RaftCoreInternalApi fun readClientConfigCache(
        scope: ServerFeatureFlagLastKnownScope,
        appBuild: String,
    ): CachedClientConfigSnapshot? {
        val normalizedBuild = appBuild.trim()
        val entry =
            clientConfigEntries().firstOrNull { candidate ->
                candidate.environmentId == scope.environmentId &&
                    candidate.accountId == scope.accountId &&
                    candidate.serverId == scope.serverId &&
                    candidate.appBuild == normalizedBuild &&
                    candidate.etag.isNotBlank()
            } ?: return null
        return CachedClientConfigSnapshot(
            etag = entry.etag,
            flags = entry.flags,
            variants = entry.variants,
            traceSample = entry.traceSample,
        )
    }

    /**
     * Persists `(etag, sparse snapshot)` for `(scope, appBuild)` only if [scope] is still the
     * active binding. Drops entries of any other `(environment, account)` so account switches
     * never retain prior-account ETag caches on disk.
     */
    @RaftCoreInternalApi fun writeClientConfigCacheIfCurrent(
        scope: ServerFeatureFlagLastKnownScope,
        appBuild: String,
        entry: CachedClientConfigSnapshot,
    ): Boolean {
        val trimmedEtag = entry.etag.trim()
        if (trimmedEtag.isEmpty()) return false
        val normalizedBuild = appBuild.trim()
        return synchronized(lock) {
            if (scopeFor(ServerId(scope.serverId)) != scope) return@synchronized false
            val replacement =
                PersistedClientConfigEntry(
                    environmentId = scope.environmentId,
                    accountId = scope.accountId,
                    serverId = scope.serverId,
                    appBuild = normalizedBuild,
                    etag = trimmedEtag,
                    flags = entry.flags,
                    variants = entry.variants,
                    traceSample = entry.traceSample,
                )
            val next =
                clientConfigEntries().filter { existing ->
                    existing.environmentId == scope.environmentId &&
                        existing.accountId == scope.accountId &&
                        !(existing.serverId == scope.serverId && existing.appBuild == normalizedBuild)
                } + replacement
            store.putString(
                SERVER_FEATURE_FLAG_CLIENT_CONFIG_CACHE_STORAGE_KEY,
                lastKnownJson.encodeToString(PersistedClientConfigDocument(entries = next)),
            )
            cachedClientConfig = next
            true
        }
    }

    fun clearAll() {
        synchronized(lock) {
            store.putString(SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY, null)
            store.putString(SERVER_FEATURE_FLAG_CLIENT_CONFIG_CACHE_STORAGE_KEY, null)
            cached = emptyList()
            cachedClientConfig = emptyList()
        }
    }

    private fun entries(): List<PersistedServerFeatureFlagLastKnown> =
        cached ?: synchronized(lock) {
            cached ?: decode().also { cached = it }
        }

    private fun decode(): List<PersistedServerFeatureFlagLastKnown> =
        store.getString(SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY)
            ?.takeIf { it.isNotBlank() }
            ?.let { encoded ->
                runCatching {
                    lastKnownJson.decodeFromString<PersistedServerFeatureFlagLastKnownDocument>(encoded).entries
                }.getOrNull()
            }
            .orEmpty()
            .filter { entry ->
                entry.environmentId.isNotBlank() && entry.accountId.isNotBlank() && entry.serverId.isNotBlank()
            }

    private fun clientConfigEntries(): List<PersistedClientConfigEntry> =
        cachedClientConfig ?: synchronized(lock) {
            cachedClientConfig ?: decodeClientConfig().also { cachedClientConfig = it }
        }

    private fun decodeClientConfig(): List<PersistedClientConfigEntry> =
        store.getString(SERVER_FEATURE_FLAG_CLIENT_CONFIG_CACHE_STORAGE_KEY)
            ?.takeIf { it.isNotBlank() }
            ?.let { encoded ->
                runCatching {
                    lastKnownJson.decodeFromString<PersistedClientConfigDocument>(encoded).entries
                }.getOrNull()
            }
            .orEmpty()
            .filter { entry ->
                entry.environmentId.isNotBlank() &&
                    entry.accountId.isNotBlank() &&
                    entry.serverId.isNotBlank() &&
                    entry.etag.isNotBlank()
            }

    private fun PersistedServerFeatureFlagLastKnown.matches(scope: ServerFeatureFlagLastKnownScope): Boolean =
        environmentId == scope.environmentId && accountId == scope.accountId && serverId == scope.serverId

    companion object {
        private val lastKnownJson = Json { ignoreUnknownKeys = true }

        /**
         * Reads the last accepted server evaluation for [key] directly from [store] during early
         * process cold start (before `RaftSharedStoreRegistry` or `accountBinding` are bound).
         *
         * Because [writeIfCurrent] retains entries for only the single active `(environment, account)`
         * and [clearAll] wipes storage on sign-out:
         * - When [preferredServerId] is provided, only that server's stored value is consulted so
         *   an explicit `false` on the active server is never overridden by another server's `true`.
         * - When [preferredServerId] is `null` (pre-auth-store first frame), returns `true` iff any
         *   server of the last signed-in account had [key] enabled.
         */
        fun readColdStartFlag(
            store: SharedPreferenceStore,
            key: String,
            preferredServerId: String? = null,
            preferredEnvironmentId: String? = null,
            preferredAccountId: String? = null,
        ): Boolean {
            if (key !in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS) return false
            val encoded = runCatching { store.getString(SERVER_FEATURE_FLAG_LAST_KNOWN_STORAGE_KEY) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: return false
            val targetEnv = preferredEnvironmentId?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            val targetAccount = preferredAccountId?.trim()?.takeIf { it.isNotEmpty() }
            val entries =
                runCatching {
                    lastKnownJson.decodeFromString<PersistedServerFeatureFlagLastKnownDocument>(encoded).entries
                }.getOrNull()
                    .orEmpty()
                    .filter { entry ->
                        entry.environmentId.isNotBlank() &&
                            entry.accountId.isNotBlank() &&
                            entry.serverId.isNotBlank() &&
                            (targetEnv == null || entry.environmentId.trim().trimEnd('/') == targetEnv) &&
                            (targetAccount == null || entry.accountId.trim() == targetAccount)
                    }
            if (entries.isEmpty()) return false
            val targetServer = preferredServerId?.trim()?.takeIf { it.isNotEmpty() }
            if (targetServer != null) {
                return entries.firstOrNull { it.serverId == targetServer }?.values?.get(key) == true
            }
            return entries.any { it.values[key] == true }
        }
    }
}
