package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import app.cash.sqldelight.db.SqlDriver
import java.io.File
import java.io.RandomAccessFile
import java.util.Properties

// Connections are reused (RaftDesktopSqliteDriver): SQLDelight's JdbcSqliteDriver reopened the file
// for every statement, on the UI thread for the pages' reads.
@RaftCoreInternalApi actual fun openPlatformRaftSqlDriver(): SqlDriver =
    RaftDesktopSqliteDriver.open(
        url = "jdbc:sqlite:" + File(RaftDesktopPaths.databaseDir, RaftSqlDatabase.DatabaseName).absolutePath,
        properties = Properties(),
        schema = RaftSqlDatabase.Schema,
    )

@RaftCoreInternalApi actual fun openPlatformRaftOutboxSqlDriver(): SqlDriver =
    RaftDesktopSqliteDriver.open(
        url = "jdbc:sqlite:" + File(RaftDesktopPaths.databaseDir, RaftOutboxSqlDatabase.DatabaseName).absolutePath,
        properties = Properties(),
        schema = RaftOutboxSqlDatabase.Schema,
    )

@RaftCoreInternalApi actual fun deletePlatformRaftCacheDatabaseFiles(databaseName: String) {
    val dbFile = File(RaftDesktopPaths.databaseDir, databaseName)
    listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
        val candidate = File("${dbFile.absolutePath}$suffix")
        if (candidate.exists()) runCatching { candidate.delete() }
    }
}

@RaftCoreInternalApi actual fun platformCacheDbAutoResetKeyStore(): CacheDbAutoResetKeyStore =
    object : CacheDbAutoResetKeyStore {
        private fun keyFile(): File = File(RaftDesktopPaths.databaseDir, "raft_cache_db_auto_reset.key")

        override fun readLastResetKey(): String? =
            runCatching {
                val file = keyFile()
                if (!file.isFile) null else file.readText().trim().takeIf { it.isNotEmpty() }
            }.getOrNull()

        override fun writeLastResetKey(key: String) {
            runCatching {
                val file = keyFile()
                file.parentFile?.mkdirs()
                file.writeText(key)
            }
        }
    }

@RaftCoreInternalApi actual fun readSqliteUserVersionReadOnly(
    databaseName: String,
    basePath: String?,
): Long? {
    val databaseFile = File(basePath ?: RaftDesktopPaths.databaseDir.absolutePath, databaseName)
    if (!databaseFile.exists()) return null
    check(databaseFile.isFile) { "SQLite database path is not a regular file" }
    return RandomAccessFile(databaseFile, "r").use { database ->
        val walFile = File("${databaseFile.absolutePath}-wal")
        if (!walFile.exists()) {
            readSqliteUserVersionFromFiles(DesktopSqliteReadOnlyFile(database), wal = null)
        } else {
            RandomAccessFile(walFile, "r").use { wal ->
                readSqliteUserVersionFromFiles(DesktopSqliteReadOnlyFile(database), DesktopSqliteReadOnlyFile(wal))
            }
        }
    }
}

private class DesktopSqliteReadOnlyFile(private val file: RandomAccessFile) : SqliteReadOnlyFile {
    override val size: Long = file.length()

    override fun read(offset: Long, byteCount: Int): ByteArray =
        ByteArray(byteCount).also { bytes ->
            file.seek(offset)
            file.readFully(bytes)
        }
}

/** In-process only, as on Android: no platform listener consumes app-scope events. */
@RaftCoreInternalApi actual fun createRaftPlatformEventBus(): RaftEventBus = RaftEnhancedNotifyCenter

// Pasted files and images (fileRef = absolute path). TODO(desktop): a file picker.
@RaftCoreInternalApi actual fun createDefaultPlatformFileResolver(): RaftPlatformFileResolver? = RaftDesktopPlatformFileResolver()

/**
 * Posts a host event to the shared app-scope bus on the UI thread (Android:
 * `postAndroidAppScopeEvent`). [eventDataJson] is a JSON object.
 */
fun postDesktopAppScopeEvent(eventName: String, eventDataJson: String, source: String = "desktop") {
    val data = build.raft.app.parseRaftJsonObject(eventDataJson)
    javax.swing.SwingUtilities.invokeLater {
        RaftEventBuses.appScope().post(eventName = eventName, eventData = data, crossProcess = false, source = source)
    }
}
