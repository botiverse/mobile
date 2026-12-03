package build.raft.app.data

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import build.raft.app.RaftCoreInternalApi
import java.io.File
import java.io.RandomAccessFile

private const val CACHE_DB_RECOVERY_PREFS_NAME: String = "raft_cache_db_recovery"
private const val KEY_LAST_CACHE_DB_AUTO_RESET: String = "lastCacheDbAutoResetKey"

@RaftCoreInternalApi actual fun openPlatformRaftSqlDriver(): SqlDriver =
    AndroidSqliteDriver(
        schema = RaftSqlDatabase.Schema,
        context = RaftAndroidSqlDatabaseContext.require(),
        name = RaftSqlDatabase.DatabaseName
    )

@RaftCoreInternalApi actual fun openPlatformRaftOutboxSqlDriver(): SqlDriver =
    AndroidSqliteDriver(
        schema = RaftOutboxSqlDatabase.Schema,
        context = RaftAndroidSqlDatabaseContext.require(),
        name = RaftOutboxSqlDatabase.DatabaseName,
    )

@RaftCoreInternalApi actual fun deletePlatformRaftCacheDatabaseFiles(databaseName: String) {
    val context = RaftAndroidSqlDatabaseContext.require()
    runCatching { context.deleteDatabase(databaseName) }
    val dbFile = context.getDatabasePath(databaseName)
    listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
        val file = File("${dbFile.absolutePath}$suffix")
        if (file.exists()) runCatching { file.delete() }
    }
}

@RaftCoreInternalApi actual fun platformCacheDbAutoResetKeyStore(): CacheDbAutoResetKeyStore =
    object : CacheDbAutoResetKeyStore {
        override fun readLastResetKey(): String? =
            RaftAndroidSqlDatabaseContext.require()
                .getSharedPreferences(CACHE_DB_RECOVERY_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_CACHE_DB_AUTO_RESET, null)

        override fun writeLastResetKey(key: String) {
            RaftAndroidSqlDatabaseContext.require()
                .getSharedPreferences(CACHE_DB_RECOVERY_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_CACHE_DB_AUTO_RESET, key)
                .commit()
        }
    }

@RaftCoreInternalApi actual fun readSqliteUserVersionReadOnly(
    databaseName: String,
    basePath: String?,
): Long? {
    val databaseFile =
        basePath?.let { directory -> File(directory, databaseName) }
            ?: RaftAndroidSqlDatabaseContext.require().getDatabasePath(databaseName)
    if (!databaseFile.exists()) return null
    check(databaseFile.isFile) { "SQLite database path is not a regular file" }

    return RandomAccessFile(databaseFile, "r").use { database ->
        val databaseReader = JavaSqliteReadOnlyFile(database)
        val walFile = File("${databaseFile.absolutePath}-wal")
        if (!walFile.exists()) {
            readSqliteUserVersionFromFiles(databaseReader, wal = null)
        } else {
            check(walFile.isFile) { "SQLite WAL path is not a regular file" }
            RandomAccessFile(walFile, "r").use { wal ->
                readSqliteUserVersionFromFiles(databaseReader, JavaSqliteReadOnlyFile(wal))
            }
        }
    }
}

private class JavaSqliteReadOnlyFile(
    private val file: RandomAccessFile,
) : SqliteReadOnlyFile {
    override val size: Long = file.length()

    override fun read(
        offset: Long,
        byteCount: Int,
    ): ByteArray =
        ByteArray(byteCount).also { bytes ->
            file.seek(offset)
            file.readFully(bytes)
        }
}

object RaftAndroidSqlDatabaseContext {
    /**
     * File name of the shared SQLDelight database under the app's databases dir.
     * The Android host's Storage page sizes this file; it reads the name from here
     * so it can never drift from the driver again (it counted a non-existent
     * `slock_shared.db` and always showed 0 B).
     */
    const val DatabaseFileName: String = RaftSqlDatabase.DatabaseName

    /** Dedicated physical outbox SQLite database file name (`raft_outbox.db`). */
    const val OutboxDatabaseFileName: String = RaftOutboxSqlDatabase.DatabaseName

    /** SharedPreferences XML file holding the per-device cache DB auto-reset guard key. */
    const val RecoveryPrefsFileName: String = "$CACHE_DB_RECOVERY_PREFS_NAME.xml"

    private var context: Context? = null

    fun init(context: Context) {
        this.context = context.applicationContext
    }

    @RaftCoreInternalApi fun require(): Context =
        context ?: error("Slock Android SQLDelight context has not been initialized")
}
