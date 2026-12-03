package build.raft.app.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import build.raft.app.RaftCoreInternalApi
import build.raft.app.shared.data.outbox.RaftOutboxDatabase
import build.raft.app.shared.data.outbox.RaftOutboxDatabaseQueries

/**
 * Dedicated SQLDelight database (`raft_outbox.db`) holding client-owned pending sends
 * (`outboxMessageEntity` and `threadPendingSendEntity`), physically isolated from the
 * cache database (`slock_cache_v4.db`) so cache DB auto-reset never touches unsent messages.
 */
@RaftCoreInternalApi class RaftOutboxSqlDatabase(
    private val driver: SqlDriver,
) {
    init {
        driver.executeQuery<Unit>(
            identifier = null,
            sql = "PRAGMA user_version",
            mapper = { QueryResult.Value(Unit) },
            parameters = 0,
            binders = null,
        )
    }

    private val database: RaftOutboxDatabase = RaftOutboxDatabase(driver)
    val queries: RaftOutboxDatabaseQueries = database.raftOutboxDatabaseQueries

    fun transactionBlocking(block: RaftOutboxSqlDatabase.() -> Unit) {
        RaftStoreThreading.checkNotOnStoreDispatcher("RaftOutboxSqlDatabase.transactionBlocking")
        database.transaction { block(this@RaftOutboxSqlDatabase) }
    }

    fun close() {
        driver.close()
    }

    companion object {
        const val DatabaseName: String = "raft_outbox.db"
        val Schema = RaftOutboxDatabase.Schema
    }
}

/** Result of one-time migration copying legacy pending sends from `slock_cache_v4.db` into `raft_outbox.db`. */
@RaftCoreInternalApi data class LegacyOutboxMigrationResult(
    val migratedOutboxCount: Int,
    val migratedPendingSendCount: Int,
)

/**
 * Opens the dedicated `raft_outbox.db` database on the active platform.
 */
@RaftCoreInternalApi fun createRaftOutboxSqlDatabase(): RaftOutboxSqlDatabase =
    RaftOutboxSqlDatabase(openPlatformRaftOutboxSqlDriver())

/**
 * One-time idempotent migration copying any legacy `outboxMessageEntity` and `threadPendingSendEntity`
 * rows from [cacheDatabase] (`slock_cache_v4.db`) into [outboxDatabase] (`raft_outbox.db`).
 *
 * Commits into `raft_outbox.db` BEFORE deleting the legacy copies from `slock_cache_v4.db`, so a crash
 * mid-migration never loses a pending send.
 */
@RaftCoreInternalApi fun migrateLegacyOutboxFromCacheDatabase(
    cacheDatabase: RaftSqlDatabase,
    outboxDatabase: RaftOutboxSqlDatabase,
): LegacyOutboxMigrationResult {
    val legacyOutboxRows = cacheDatabase.queries.selectAllLegacyOutboxMessages().executeAsList()
    val legacyPendingSends = cacheDatabase.queries.selectAllLegacyThreadPendingSends().executeAsList()
    if (legacyOutboxRows.isEmpty() && legacyPendingSends.isEmpty()) {
        return LegacyOutboxMigrationResult(migratedOutboxCount = 0, migratedPendingSendCount = 0)
    }

    outboxDatabase.transactionBlocking {
        legacyOutboxRows.forEach { row ->
            queries.insertOutboxMessageIfAbsent(
                localId = row.localId,
                serverId = row.serverId,
                channelId = row.channelId,
                body = row.body,
                attachmentIdsJson = row.attachmentIdsJson,
                asTask = row.asTask,
                status = row.status,
                createdAtMs = row.createdAtMs,
                lastErrorCode = row.lastErrorCode,
            )
        }
        legacyPendingSends.forEach { row ->
            queries.insertThreadPendingSendIfAbsent(
                environmentId = row.environmentId,
                principalId = row.principalId,
                serverId = row.serverId,
                ownerScopeId = row.ownerScopeId,
                authGeneration = row.authGeneration,
                selectionGeneration = row.selectionGeneration,
                routeInstanceKey = row.routeInstanceKey,
                routeSurfaceKind = row.routeSurfaceKind,
                routeChannelKind = row.routeChannelKind,
                routeParentConversationKind = row.routeParentConversationKind,
                routeTimelineKey = row.routeTimelineKey,
                routeParentKey = row.routeParentKey,
                localId = row.localId,
                randomId = row.randomId,
                messageJson = row.messageJson,
                pendingContextJson = row.pendingContextJson,
                status = row.status,
                createdAtMs = row.createdAtMs,
                lastErrorCode = row.lastErrorCode,
                lastErrorMessage = row.lastErrorMessage,
            )
        }
    }

    cacheDatabase.transactionBlocking {
        if (legacyOutboxRows.isNotEmpty()) queries.deleteAllLegacyOutboxMessages()
        if (legacyPendingSends.isNotEmpty()) queries.deleteAllLegacyThreadPendingSends()
    }

    return LegacyOutboxMigrationResult(
        migratedOutboxCount = legacyOutboxRows.size,
        migratedPendingSendCount = legacyPendingSends.size,
    )
}
