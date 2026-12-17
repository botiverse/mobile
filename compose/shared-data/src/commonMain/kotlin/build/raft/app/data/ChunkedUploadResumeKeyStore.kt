package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Local resume key for one chunked attachment upload (#raft-architecture:#85,
 * docs/contracts/attachment-chunked-upload.md, slock #19276 / #19303 / #19304 / #19331).
 *
 * Strictly scoped per `(environmentId, accountId, serverId)` and **never** persists presigned URLs
 * or request headers. Stores the picked file's identity (`sizeBytes`, `fileRef`; optional
 * `fileLastModifiedMs` is omitted on mobile because picker temp copies get fresh mtimes) and a
 * SHA-256 of its first `headBytes` (at most 8 MiB) so re-picking the same file resumes only when
 * the bytes match, and mismatched non-in-flight sessions created by this device can be cancelled
 * to release quota immediately.
 */
@Serializable
@RaftCoreInternalApi data class ChunkedUploadResumeEntry(
    val uploadId: String,
    val clientRequestId: String,
    val environmentId: String = "",
    val accountId: String = "",
    val serverId: String = "",
    val channelId: String = "",
    val filename: String = "",
    val sizeBytes: Long,
    val fileLastModifiedMs: Long? = null,
    val fileRef: String? = null,
    val headBytes: Long,
    val headSha256: String,
    val savedAtMs: Long,
    val expiresAtMs: Long? = null,
    /** Declared `videoEncoding` (`"client_compressed"` | `"original"` | null), #raft-architecture:#85. */
    val videoEncoding: String? = null,
    /** Managed temp compressed file ref for this chunked session, when `videoEncoding == "client_compressed"`. */
    val compressedTempFileRef: String? = null,
    /** Original picked file name/size when this entry uploads a compressed video. */
    val sourceFileName: String? = null,
    val sourceSizeBytes: Long? = null,
)

@RaftCoreInternalApi enum class ChunkedUploadResumeKeyMatch {
    /** Local key exists for this scope, size and head SHA-256 match the picked file. */
    Match,

    /** Local key exists for this scope (this device created the session), but bytes/size differ. */
    Mismatch,

    /** No local key on this device (created elsewhere, expired, or storage cleared). */
    Missing,
}

@RaftCoreInternalApi interface ChunkedUploadResumeKeyStore {
    fun get(
        uploadId: String,
        environmentId: String,
        accountId: String,
        serverId: String,
    ): ChunkedUploadResumeEntry?

    fun put(entry: ChunkedUploadResumeEntry)

    fun delete(uploadId: String)

    fun entriesFor(
        environmentId: String,
        accountId: String,
        serverId: String,
        channelId: String? = null,
    ): List<ChunkedUploadResumeEntry>

    /**
     * Sign-out / account-switch cleanup (slock #19331):
     * - When [accountId] is non-blank: removes every entry owned by that account (within
     *   [environmentId] when non-blank) plus any unowned entries (`accountId.isBlank()`); other
     *   accounts' entries are kept.
     * - When [accountId] is null/blank: removes only unowned entries so another signed-in person's
     *   keys are never dropped.
     */
    fun purgeForAccount(environmentId: String?, accountId: String?): Int

    /** Server access lost cleanup: drops entries belonging to [serverId] (and [accountId] if given). */
    fun purgeForServer(serverId: String, accountId: String?): Int
}

@RaftCoreInternalApi const val CHUNKED_UPLOAD_RESUME_HEAD_MAX_BYTES: Long = 8L * 1024L * 1024L
private const val CHUNKED_UPLOAD_RESUME_STORAGE_KEY = "raft.chunkedUploadResumeKeys.v1"
private const val CHUNKED_UPLOAD_RESUME_MAX_AGE_MS: Long = 2L * 24L * 60L * 60L * 1000L
private const val CHUNKED_UPLOAD_RESUME_MAX_ENTRIES: Int = 50

private val chunkedResumeStoreJson = Json { ignoreUnknownKeys = true }

@RaftCoreInternalApi class KeyValueChunkedUploadResumeKeyStore(
    private val keyValueStore: RaftKeyValueStore,
    private val nowMillis: () -> Long = ::defaultNowMillis,
) : ChunkedUploadResumeKeyStore {
    private val lock = SynchronizedObject()

    override fun get(
        uploadId: String,
        environmentId: String,
        accountId: String,
        serverId: String,
    ): ChunkedUploadResumeEntry? {
        val cleanId = uploadId.trim()
        if (cleanId.isEmpty()) return null
        val env = environmentId.normalizedEnvironmentId()
        val acct = accountId.trim()
        val srv = serverId.trim()
        return synchronized(lock) {
            readLiveEntriesLocked()[cleanId]?.takeIf { entry ->
                entry.matchesScope(env, acct, srv)
            }
        }
    }

    override fun put(entry: ChunkedUploadResumeEntry) {
        val cleanId = entry.uploadId.trim()
        if (cleanId.isEmpty() || !isLegalAttachmentUploadSessionId(cleanId)) return
        val normalized =
            entry.copy(
                uploadId = cleanId,
                environmentId = entry.environmentId.normalizedEnvironmentId(),
                accountId = entry.accountId.trim(),
                serverId = entry.serverId.trim(),
                channelId = entry.channelId.trim(),
            )
        synchronized(lock) {
            val map = readLiveEntriesLocked().toMutableMap()
            map[cleanId] = normalized
            writeEntriesLocked(map)
        }
    }

    override fun delete(uploadId: String) {
        val cleanId = uploadId.trim()
        if (cleanId.isEmpty()) return
        synchronized(lock) {
            val map = readLiveEntriesLocked().toMutableMap()
            if (map.remove(cleanId) != null) {
                writeEntriesLocked(map)
            }
        }
    }

    override fun entriesFor(
        environmentId: String,
        accountId: String,
        serverId: String,
        channelId: String?,
    ): List<ChunkedUploadResumeEntry> {
        val env = environmentId.normalizedEnvironmentId()
        val acct = accountId.trim()
        val srv = serverId.trim()
        val ch = channelId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            readLiveEntriesLocked()
                .values
                .filter { entry ->
                    entry.matchesScope(env, acct, srv) && (ch == null || entry.channelId == ch)
                }
                .sortedByDescending { it.savedAtMs }
        }
    }

    override fun purgeForAccount(environmentId: String?, accountId: String?): Int {
        val cleanEnv = environmentId?.normalizedEnvironmentId()?.takeIf { it.isNotEmpty() }
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            val current = readLiveEntriesLocked()
            val kept = LinkedHashMap<String, ChunkedUploadResumeEntry>()
            var removed = 0
            current.forEach { (id, entry) ->
                val drop =
                    when {
                        entry.accountId.isBlank() -> true
                        cleanAccount == null -> false
                        else ->
                            entry.accountId == cleanAccount &&
                                (cleanEnv == null || entry.environmentId.isBlank() || entry.environmentId == cleanEnv)
                    }
                if (drop) {
                    removed += 1
                } else {
                    kept[id] = entry
                }
            }
            if (removed > 0) {
                writeEntriesLocked(kept)
            }
            removed
        }
    }

    override fun purgeForServer(serverId: String, accountId: String?): Int {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return 0
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            val current = readLiveEntriesLocked()
            val kept = LinkedHashMap<String, ChunkedUploadResumeEntry>()
            var removed = 0
            current.forEach { (id, entry) ->
                val drop =
                    entry.serverId == cleanServer &&
                        (cleanAccount == null || entry.accountId.isBlank() || entry.accountId == cleanAccount)
                if (drop) {
                    removed += 1
                } else {
                    kept[id] = entry
                }
            }
            if (removed > 0) {
                writeEntriesLocked(kept)
            }
            removed
        }
    }

    private fun ChunkedUploadResumeEntry.matchesScope(
        env: String,
        acct: String,
        srv: String,
    ): Boolean =
        (env.isEmpty() || environmentId == env) &&
            (acct.isEmpty() || accountId == acct) &&
            (srv.isEmpty() || serverId == srv)

    private fun readLiveEntriesLocked(): Map<String, ChunkedUploadResumeEntry> {
        val raw = runCatching { keyValueStore.getString(CHUNKED_UPLOAD_RESUME_STORAGE_KEY) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return emptyMap()
        val parsed =
            runCatching {
                chunkedResumeStoreJson.decodeFromString<Map<String, ChunkedUploadResumeEntry>>(raw)
            }.getOrNull()
                ?: return emptyMap()
        val now = nowMillis()
        val live = LinkedHashMap<String, ChunkedUploadResumeEntry>()
        var expiredAny = false
        parsed.forEach { (uploadId, entry) ->
            if (isLive(entry, now)) {
                live[uploadId] = entry
            } else {
                expiredAny = true
            }
        }
        if (expiredAny) {
            writeEntriesLocked(live)
        }
        return live
    }

    private fun isLive(entry: ChunkedUploadResumeEntry, now: Long): Boolean {
        if (now - entry.savedAtMs >= CHUNKED_UPLOAD_RESUME_MAX_AGE_MS) return false
        val expiresAt = entry.expiresAtMs
        if (expiresAt != null && now >= expiresAt) return false
        return entry.sizeBytes > 0L && entry.headBytes > 0L && entry.headSha256.isNotBlank()
    }

    private fun writeEntriesLocked(entries: Map<String, ChunkedUploadResumeEntry>) {
        val capped =
            entries.entries
                .sortedByDescending { (_, entry) -> entry.savedAtMs }
                .take(CHUNKED_UPLOAD_RESUME_MAX_ENTRIES)
                .associate { (k, v) -> k to v }
        runCatching {
            if (capped.isEmpty()) {
                keyValueStore.putString(CHUNKED_UPLOAD_RESUME_STORAGE_KEY, null)
            } else {
                keyValueStore.putString(
                    CHUNKED_UPLOAD_RESUME_STORAGE_KEY,
                    chunkedResumeStoreJson.encodeToString(capped),
                )
            }
        }
    }
}

/** Process-level chunked-upload resume key store, cleared per account on sign-out (slock #19331). */
@RaftCoreInternalApi object RaftProcessChunkedUploadResumeKeys {
    val store: ChunkedUploadResumeKeyStore by lazy {
        val kv =
            runCatching {
                RaftSharedKeyValueStoreProvider.create(
                    namespace = RaftLocalPreferenceStore.KuiklyNamespace,
                    storageName = "chunked upload resume keys",
                ).store
            }.getOrElse { InMemoryRaftKeyValueStore() }
        KeyValueChunkedUploadResumeKeyStore(kv)
    }
}

/**
 * Checks whether [file] (with verified [sizeBytes]) matches the locally stored resume key for
 * [uploadId] under the given authority scope.
 */
@RaftCoreInternalApi suspend fun matchChunkedUploadResumeKey(
    store: ChunkedUploadResumeKeyStore,
    uploadId: String,
    environmentId: String,
    accountId: String,
    serverId: String,
    sizeBytes: Long,
    computeHeadSha256: suspend (headBytes: Long) -> String?,
    expectedVideoEncoding: String? = null,
): ChunkedUploadResumeKeyMatch {
    val kept = store.get(uploadId, environmentId, accountId, serverId)
        ?: return ChunkedUploadResumeKeyMatch.Missing
    if (kept.sizeBytes != sizeBytes) return ChunkedUploadResumeKeyMatch.Mismatch
    val normalizedKeptEncoding = kept.videoEncoding?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedExpectedEncoding = expectedVideoEncoding?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedKeptEncoding != normalizedExpectedEncoding) return ChunkedUploadResumeKeyMatch.Mismatch
    val actualHash = computeHeadSha256(kept.headBytes) ?: return ChunkedUploadResumeKeyMatch.Missing
    return if (actualHash.equals(kept.headSha256, ignoreCase = true)) {
        ChunkedUploadResumeKeyMatch.Match
    } else {
        ChunkedUploadResumeKeyMatch.Mismatch
    }
}
