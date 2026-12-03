package build.raft.app.data

import app.cash.sqldelight.db.SqlDriver
import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.network.sync.MessageSyncEngineMetrics

/**
 * Lightweight platform key-value persistence (independent of SQLite) tracking the last
 * `<appVersion>:<schemaVersion>` that executed a cache DB auto-reset.
 */
@RaftCoreInternalApi interface CacheDbAutoResetKeyStore {
    fun readLastResetKey(): String?
    fun writeLastResetKey(key: String)
}

/**
 * Policy governing max-1 cache database auto-reset per `(appVersion, schemaVersion)` (RFC v2 §5).
 * Only deletes `slock_cache_v4.db` (and its `-wal`/`-shm`/`-journal` sidecars) — never touches
 * `raft_outbox.db` or auth Keychain/Keystore credentials.
 */
@RaftCoreInternalApi data class CacheDbAutoResetPolicy(
    val appVersion: String,
    val keyStore: CacheDbAutoResetKeyStore,
    val deleteCacheDatabaseFiles: () -> Unit,
    val onAutoReset: (appVersion: String, schemaVersion: Long, reason: String) -> Unit = { version, schema, reason ->
        MessageSyncEngineMetrics.recordDbAutoReset(
            appVersion = version,
            schemaVersion = schema,
            reason = reason,
        )
    },
    val onAutoResetBlocked: (appVersion: String, schemaVersion: Long, reason: String, error: Throwable) -> Unit =
        { _, _, _, _ -> },
) {
    fun resetKeyFor(schemaVersion: Long): String = "${appVersion.trim().ifEmpty { "unknown" }}:$schemaVersion"
}

/**
 * The single production database-open entry: every path that needs the shared SQLDelight cache
 * database (`slock_cache_v4.db`) goes through here.
 */
@RaftCoreInternalApi fun createRaftSqlDatabase(): RaftSqlDatabase =
    openRaftSqlDatabase(
        readDatabaseVersion = { readSqliteUserVersionReadOnly(RaftSqlDatabase.DatabaseName) },
        supportedVersion = RaftSqlDatabase.Schema.version,
        openDriver = ::openPlatformRaftSqlDriver,
        autoReset = platformCacheDbAutoResetPolicy(),
    )

/**
 * Checks the stored schema version with read-only file I/O, then opens SQLDelight.
 *
 * When [autoReset] is null (explicit launch-gate tests), a database newer than [supportedVersion]
 * throws [RaftDatabaseNewerThanAppException] without calling [openDriver], and preflight/open errors
 * propagate directly.
 *
 * When [autoReset] is supplied (production [createRaftSqlDatabase]), any migration failure,
 * corruption, or version downgrade (`dbVersion > supportedVersion`) checks
 * `lastCacheDbAutoResetKey = "<appVersion>:<schemaVersion>"`:
 * - First failure on this `(appVersion, schemaVersion)`: saves the key, records `db_auto_reset_count`,
 *   deletes `slock_cache_v4.db` (+ `-wal`/`-shm`/`-journal`), and recreates cleanly once.
 * - Second failure on the SAME `(appVersion, schemaVersion)`: does NOT loop-delete; surfaces the
 *   original error cleanly via [CacheDbAutoResetPolicy.onAutoResetBlocked].
 */
@RaftCoreInternalApi fun openRaftSqlDatabase(
    readDatabaseVersion: () -> Long?,
    supportedVersion: Long,
    openDriver: () -> SqlDriver,
    autoReset: CacheDbAutoResetPolicy? = null,
): RaftSqlDatabase {
    var failureReason = "open_or_migration_failed"
    val firstFailure: Throwable =
        try {
            val databaseVersion =
                try {
                    readDatabaseVersion()
                } catch (preflightError: Throwable) {
                    failureReason = "corrupt_header"
                    throw preflightError
                }
            if (databaseVersion != null && databaseVersion > supportedVersion) {
                failureReason = "version_downgrade"
                throw RaftDatabaseNewerThanAppException(
                    RaftDatabaseVersionMismatch(
                        databaseVersion = databaseVersion,
                        supportedVersion = supportedVersion,
                    ),
                )
            }
            return RaftSqlDatabase(openDriver())
        } catch (throwable: Throwable) {
            throwable
        }

    val policy = autoReset ?: throw firstFailure
    val normalizedAppVersion = policy.appVersion.trim().ifEmpty { "unknown" }
    val resetKey = policy.resetKeyFor(supportedVersion)
    val lastResetKey = runCatching { policy.keyStore.readLastResetKey() }.getOrNull()
    if (lastResetKey == resetKey) {
        runCatching {
            policy.onAutoResetBlocked(normalizedAppVersion, supportedVersion, failureReason, firstFailure)
        }
        throw firstFailure
    }

    // Persist the reset key BEFORE deleting & retrying so even a hard native crash during recreate
    // cannot loop-delete on the next launch (max-1 auto-reset per appVersion:schemaVersion).
    runCatching { policy.keyStore.writeLastResetKey(resetKey) }
    runCatching { policy.onAutoReset(normalizedAppVersion, supportedVersion, failureReason) }
    runCatching { policy.deleteCacheDatabaseFiles() }
    return RaftSqlDatabase(openDriver())
}

@RaftCoreInternalApi fun platformCacheDbAutoResetPolicy(): CacheDbAutoResetPolicy {
    val appVersion =
        RaftAppIdentityRegistry.current()
            ?.version
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "unknown"
    return CacheDbAutoResetPolicy(
        appVersion = appVersion,
        keyStore = platformCacheDbAutoResetKeyStore(),
        deleteCacheDatabaseFiles = { deletePlatformRaftCacheDatabaseFiles(RaftSqlDatabase.DatabaseName) },
    )
}

/** Platform SQLDelight driver for [RaftSqlDatabase.DatabaseName]. Only [createRaftSqlDatabase] calls it. */
@RaftCoreInternalApi expect fun openPlatformRaftSqlDriver(): SqlDriver

/** Platform SQLDelight driver for [RaftOutboxSqlDatabase.DatabaseName] (`raft_outbox.db`). */
@RaftCoreInternalApi expect fun openPlatformRaftOutboxSqlDriver(): SqlDriver

/** Deletes [databaseName] and its `-wal`/`-shm`/`-journal` sidecars on the active platform. */
@RaftCoreInternalApi expect fun deletePlatformRaftCacheDatabaseFiles(databaseName: String)

/** Platform lightweight preference store (independent of SQLite) for `lastCacheDbAutoResetKey`. */
@RaftCoreInternalApi expect fun platformCacheDbAutoResetKeyStore(): CacheDbAutoResetKeyStore

/**
 * Reads SQLite's stored schema version without creating the database, running migrations, or
 * opening the file through SQLite.
 *
 * A missing database returns null so [createRaftSqlDatabase] remains the sole owner of database
 * creation. Platform implementations must use read-only file I/O for the database and WAL; even a
 * read-only SQLite connection may update the WAL shared-memory file.
 */
@RaftCoreInternalApi expect fun readSqliteUserVersionReadOnly(
    databaseName: String,
    basePath: String? = null,
): Long?
