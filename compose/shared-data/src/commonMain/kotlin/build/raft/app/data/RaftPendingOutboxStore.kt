package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Dedicated app-scope MMKV namespace for durable pending sends and outbox rows (`slockPendingOutbox`).
 *
 * Physically separate from the disposable SQLite cache (`slock_cache_v4.db`), so wiping & rebuilding
 * `slock_cache_v4.db` on schema migration failure, downgrade, or corruption never touches pending
 * user sends and survives process death via MMKV mmap storage.
 */
const val RAFT_PENDING_OUTBOX_MMKV_NAMESPACE: String = "slockPendingOutbox"

/**
 * Status set on pending sends preserved across sign-out (RFC v9 §6.3 Guardrail 4):
 * prevents [ThreadPendingSendDrainer] from ever auto-sending stale outbox messages upon re-login;
 * the user must explicitly confirm Send or Discard in the re-login prompt.
 */
@RaftCoreInternalApi
const val PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION: String = "awaiting_relogin_confirmation"

@RaftCoreInternalApi
data class PreservedOutboxEntrySummary(
    val localId: String,
    val serverId: String,
    val channelId: String,
    val createdAtMs: Long,
    val fromThreadPendingSend: Boolean,
)

@RaftCoreInternalApi
@Serializable
data class PendingOutboxMessageRecord(
    val localId: String,
    val serverId: String,
    val channelId: String,
    val body: String,
    val attachmentIdsJson: String,
    val asTask: Long,
    val status: String,
    val createdAtMs: Long,
    val lastErrorCode: String? = null,
    val environmentId: String = LEGACY_OUTBOX_PARTITION_ENV,
    val principalId: String = LEGACY_OUTBOX_PARTITION_PRINCIPAL,
) {
    companion object {
        const val LEGACY_OUTBOX_PARTITION_ENV: String = "_legacy_env"
        const val LEGACY_OUTBOX_PARTITION_PRINCIPAL: String = "_legacy_principal"
    }
}

@RaftCoreInternalApi
@Serializable
data class PersistedThreadPendingSendRecord(
    val environmentId: String,
    val principalId: String,
    val serverId: String,
    val ownerScopeId: String,
    val authGeneration: Long,
    val selectionGeneration: Long,
    val routeInstanceKey: String,
    val routeSurfaceKind: String,
    val routeChannelKind: String? = null,
    val routeParentConversationKind: String? = null,
    val routeTimelineKey: String? = null,
    val routeParentKey: String? = null,
    val localId: String,
    val randomId: String,
    val messageJson: String,
    val pendingContextJson: String,
    val status: String,
    val createdAtMs: Long,
    val lastErrorCode: String? = null,
    val lastErrorMessage: String? = null,
)

@RaftCoreInternalApi
data class LegacyOutboxMigrationResult(
    val migratedOutboxCount: Int,
    val migratedPendingSendCount: Int,
)

@Serializable
private data class OutboxPartitionEntry(
    val environmentId: String,
    val principalId: String,
)

/**
 * Cross-platform MMKV-backed durable store for pending sends and outbox rows inside
 * [RAFT_PENDING_OUTBOX_MMKV_NAMESPACE] (`slockPendingOutbox`).
 *
 * Rows are strictly partitioned by `(environmentId, principalId)` keys in MMKV so account switches
 * and multi-environment usage stay isolated and every mutation persists synchronously to the
 * underlying [RaftKeyValueStore].
 */
@RaftCoreInternalApi
class RaftPendingOutboxStore(
    private val keyValueStore: RaftKeyValueStore,
    private val json: Json = DefaultJson,
) {
    private val lock = SynchronizedObject()

    fun <T> transactionBlocking(block: () -> T): T = synchronized(lock) { block() }

    // -------------------------------------------------------------------------
    // Thread pending sends (partitioned by environmentId + principalId)
    // -------------------------------------------------------------------------

    fun insertThreadPendingSend(row: PersistedThreadPendingSendRecord) {
        synchronized(lock) {
            val rows = readPendingSendsLocked(row.environmentId, row.principalId).toMutableList()
            val primaryKeyConflict = rows.any { it.matchesPrimaryKey(row) }
            val randomIdConflict = rows.any { it.matchesRandomIdKey(row) }
            check(!primaryKeyConflict && !randomIdConflict) {
                "Duplicate thread pending send for localId=${row.localId} randomId=${row.randomId}"
            }
            rows.add(row)
            writePendingSendsLocked(row.environmentId, row.principalId, rows)
        }
    }

    fun insertThreadPendingSendIfAbsent(row: PersistedThreadPendingSendRecord): Boolean =
        synchronized(lock) {
            val rows = readPendingSendsLocked(row.environmentId, row.principalId).toMutableList()
            if (rows.any { it.matchesPrimaryKey(row) || it.matchesRandomIdKey(row) }) {
                return@synchronized false
            }
            rows.add(row)
            writePendingSendsLocked(row.environmentId, row.principalId, rows)
            true
        }

    fun updateThreadPendingSendSending(
        messageJson: String,
        pendingContextJson: String,
        createdAtMs: Long,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long =
        synchronized(lock) {
            mutatePendingSendsLocked(environmentId, principalId) { row ->
                if (
                    row.serverId == serverId &&
                    row.ownerScopeId == ownerScopeId &&
                    row.authGeneration == authGeneration &&
                    row.selectionGeneration == selectionGeneration &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId &&
                    row.randomId == randomId
                ) {
                    row.copy(
                        messageJson = messageJson,
                        pendingContextJson = pendingContextJson,
                        status = "sending",
                        createdAtMs = createdAtMs,
                        lastErrorCode = null,
                        lastErrorMessage = null,
                    )
                } else {
                    null
                }
            }
        }

    fun selectThreadPendingSendCandidates(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
    ): List<PersistedThreadPendingSendRecord> =
        synchronized(lock) {
            readPendingSendsLocked(environmentId, principalId)
                .filter { row ->
                    row.serverId == serverId &&
                        row.ownerScopeId == ownerScopeId &&
                        row.authGeneration == authGeneration &&
                        row.selectionGeneration == selectionGeneration
                }
                .sortedWith(PENDING_SEND_ORDER)
        }

    fun selectThreadPendingSendForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
    ): List<PersistedThreadPendingSendRecord> =
        synchronized(lock) {
            readPendingSendsLocked(environmentId, principalId)
                .filter { row -> row.serverId == serverId }
                .sortedWith(PENDING_SEND_ORDER)
        }

    fun updateThreadPendingSendFailure(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long =
        synchronized(lock) {
            mutatePendingSendsLocked(environmentId, principalId) { row ->
                if (
                    row.serverId == serverId &&
                    row.ownerScopeId == ownerScopeId &&
                    row.authGeneration == authGeneration &&
                    row.selectionGeneration == selectionGeneration &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId
                ) {
                    row.copy(
                        status = "failed",
                        lastErrorCode = lastErrorCode,
                        lastErrorMessage = lastErrorMessage,
                    )
                } else {
                    null
                }
            }
        }

    fun updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
    ): Long =
        synchronized(lock) {
            mutatePendingSendsLocked(environmentId, principalId) { row ->
                if (
                    row.serverId == serverId &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId
                ) {
                    row.copy(
                        status = "failed",
                        lastErrorCode = lastErrorCode,
                        lastErrorMessage = lastErrorMessage,
                    )
                } else {
                    null
                }
            }
        }

    fun updateThreadPendingSendFailureForSendOwner(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long =
        synchronized(lock) {
            mutatePendingSendsLocked(environmentId, principalId) { row ->
                if (
                    row.serverId == serverId &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId &&
                    row.randomId == randomId
                ) {
                    row.copy(
                        status = "failed",
                        lastErrorCode = lastErrorCode,
                        lastErrorMessage = lastErrorMessage,
                    )
                } else {
                    null
                }
            }
        }

    fun deleteThreadPendingSend(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long =
        synchronized(lock) {
            deletePendingSendsLocked(environmentId, principalId) { row ->
                row.serverId == serverId &&
                    row.ownerScopeId == ownerScopeId &&
                    row.authGeneration == authGeneration &&
                    row.selectionGeneration == selectionGeneration &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId
            }
        }

    fun deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        randomId: String,
    ): Long =
        synchronized(lock) {
            deletePendingSendsLocked(environmentId, principalId) { row ->
                row.serverId == serverId &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.randomId == randomId
            }
        }

    fun deleteThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        synchronized(lock) {
            deletePendingSendsLocked(environmentId, principalId) { row ->
                row.authGeneration == authGeneration
            }
        }
    }

    fun selectThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<PersistedThreadPendingSendRecord> =
        synchronized(lock) {
            readPendingSendsLocked(environmentId, principalId)
                .filter { row -> row.authGeneration == authGeneration }
        }

    fun rehomeThreadPendingSendAuthRevision(
        newAuthGeneration: Long,
        newOwnerScopeId: String,
        environmentId: String,
        principalId: String,
        serverId: String,
        oldOwnerScopeId: String,
        oldAuthGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ) {
        synchronized(lock) {
            val rows = readPendingSendsLocked(environmentId, principalId).toMutableList()
            val index = rows.indexOfFirst { row ->
                row.serverId == serverId &&
                    row.ownerScopeId == oldOwnerScopeId &&
                    row.authGeneration == oldAuthGeneration &&
                    row.selectionGeneration == selectionGeneration &&
                    row.routeInstanceKey == routeInstanceKey &&
                    row.localId == localId
            }
            if (index < 0) return@synchronized
            val rehomed = rows[index].copy(
                authGeneration = newAuthGeneration,
                ownerScopeId = newOwnerScopeId,
            )
            val conflict = rows.indices.any { otherIndex ->
                otherIndex != index && (rows[otherIndex].matchesPrimaryKey(rehomed) || rows[otherIndex].matchesRandomIdKey(rehomed))
            }
            check(!conflict) {
                "Rehome conflict for thread pending send localId=$localId authGeneration=$newAuthGeneration"
            }
            rows[index] = rehomed
            writePendingSendsLocked(environmentId, principalId, rows)
        }
    }

    fun deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        synchronized(lock) {
            deletePendingSendsLocked(environmentId, principalId) { row ->
                row.authGeneration < authGeneration
            }
        }
    }

    fun selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<PersistedThreadPendingSendRecord> =
        synchronized(lock) {
            readPendingSendsLocked(environmentId, principalId)
                .filter { row -> row.authGeneration < authGeneration }
        }

    fun deleteThreadPendingSendsForOtherPrincipals(
        environmentId: String,
        principalId: String,
    ) {
        synchronized(lock) {
            val index = readPartitionIndexLocked().toMutableList()
            val toClear = index.filter { entry ->
                entry.environmentId != environmentId || entry.principalId != principalId
            }
            toClear.forEach { entry ->
                keyValueStore.putString(pendingSendsStorageKey(entry.environmentId, entry.principalId), null)
                if (readOutboxMessagesLocked(entry.environmentId, entry.principalId).isEmpty()) {
                    index.remove(entry)
                }
            }
            writePartitionIndexLocked(index)
        }
    }

    /**
     * RFC v9 §6.3 Guardrail 4: on sign-out (when "Also clear local data" is unchecked), preserve
     * pending sends in MMKV `slockPendingOutbox` and mark them [PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION]
     * so they are NEVER silently auto-sent upon same-account re-login.
     */
    fun markPendingSendsAwaitingReLoginConfirmation(
        environmentId: String,
        principalId: String,
        authGeneration: Long? = null,
    ): Int =
        synchronized(lock) {
            val rows = readPendingSendsLocked(environmentId, principalId)
            if (rows.isEmpty()) return@synchronized 0
            var marked = 0
            val updated = rows.map { row ->
                if (
                    (authGeneration == null || row.authGeneration == authGeneration) &&
                    row.status != PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION
                ) {
                    marked += 1
                    row.copy(status = PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION)
                } else {
                    row
                }
            }
            if (marked > 0) {
                writePendingSendsLocked(environmentId, principalId, updated)
            }
            marked
        }

    /**
     * Lists preserved pending sends & outbox entries for `(environmentId, principalId)` that require
     * explicit user Send/Discard confirmation on re-login (rows marked awaiting confirmation or
     * carried over from an earlier `authGeneration`, plus any preserved generic outbox messages).
     */
    fun listPreservedOutboxForReLogin(
        environmentId: String,
        principalId: String,
        currentAuthGeneration: Long,
    ): List<PreservedOutboxEntrySummary> =
        synchronized(lock) {
            val threadRows =
                readPendingSendsLocked(environmentId, principalId)
                    .filter { row ->
                        row.status == PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION ||
                            row.authGeneration < currentAuthGeneration
                    }
                    .sortedWith(PENDING_SEND_ORDER)
                    .map { row ->
                        PreservedOutboxEntrySummary(
                            localId = row.localId,
                            serverId = row.serverId,
                            channelId = row.routeTimelineKey ?: row.routeInstanceKey,
                            createdAtMs = row.createdAtMs,
                            fromThreadPendingSend = true,
                        )
                    }
            val outboxRows =
                readOutboxMessagesLocked(environmentId, principalId)
                    .map { row ->
                        PreservedOutboxEntrySummary(
                            localId = row.localId,
                            serverId = row.serverId,
                            channelId = row.channelId,
                            createdAtMs = row.createdAtMs,
                            fromThreadPendingSend = false,
                        )
                    }
            (threadRows + outboxRows).sortedBy { it.createdAtMs }
        }

    /**
     * Explicitly releases preserved pending sends after the user taps **Send** in the re-login
     * prompt: rehomes rows into [targetAuthGeneration] with retryable `"failed"` status so the
     * drainer / thread UI can send them cleanly. Never called automatically on login.
     */
    fun confirmSendPreservedPendingSends(
        environmentId: String,
        principalId: String,
        targetAuthGeneration: Long,
        ownerScopeIdForServer: (serverId: String) -> String,
    ): Int =
        synchronized(lock) {
            val rows = readPendingSendsLocked(environmentId, principalId)
            if (rows.isEmpty()) return@synchronized 0
            var released = 0
            val updated = rows.map { row ->
                if (
                    row.status == PENDING_SEND_STATUS_AWAITING_RELOGIN_CONFIRMATION ||
                    row.authGeneration < targetAuthGeneration
                ) {
                    released += 1
                    row.copy(
                        authGeneration = targetAuthGeneration,
                        ownerScopeId = ownerScopeIdForServer(row.serverId),
                        status = "failed",
                        lastErrorCode = null,
                        lastErrorMessage = null,
                    )
                } else {
                    row
                }
            }
            if (released > 0) {
                writePendingSendsLocked(environmentId, principalId, updated)
            }
            released
        }

    /**
     * Permanently discards all preserved pending sends & outbox messages for `(environmentId, principalId)`
     * (used when user clicks **Discard** in the re-login prompt OR checks "Also clear local data" at sign-out).
     */
    fun clearPartition(
        environmentId: String,
        principalId: String,
    ): Int =
        synchronized(lock) {
            val pendingCount = readPendingSendsLocked(environmentId, principalId).size
            val outboxCount = readOutboxMessagesLocked(environmentId, principalId).size
            keyValueStore.putString(pendingSendsStorageKey(environmentId, principalId), null)
            keyValueStore.putString(outboxMessagesStorageKey(environmentId, principalId), null)
            prunePartitionIndexEntryIfEmptyLocked(environmentId, principalId)
            pendingCount + outboxCount
        }

    // -------------------------------------------------------------------------
    // Generic outbox message rows (partitioned by environmentId + principalId)
    // -------------------------------------------------------------------------

    fun insertOutboxMessageIfAbsent(record: PendingOutboxMessageRecord): Boolean =
        synchronized(lock) {
            val rows = readOutboxMessagesLocked(record.environmentId, record.principalId).toMutableList()
            if (rows.any { it.localId == record.localId }) return@synchronized false
            rows.add(record)
            writeOutboxMessagesLocked(record.environmentId, record.principalId, rows)
            true
        }

    fun updateOutboxStatus(
        localId: String,
        status: String,
        lastErrorCode: String?,
        environmentId: String = PendingOutboxMessageRecord.LEGACY_OUTBOX_PARTITION_ENV,
        principalId: String = PendingOutboxMessageRecord.LEGACY_OUTBOX_PARTITION_PRINCIPAL,
    ): Boolean =
        synchronized(lock) {
            val rows = readOutboxMessagesLocked(environmentId, principalId).toMutableList()
            val idx = rows.indexOfFirst { it.localId == localId }
            if (idx < 0) return@synchronized false
            rows[idx] = rows[idx].copy(status = status, lastErrorCode = lastErrorCode)
            writeOutboxMessagesLocked(environmentId, principalId, rows)
            true
        }

    fun selectPendingOutboxMessages(
        serverId: String,
        environmentId: String? = null,
        principalId: String? = null,
    ): List<PendingOutboxMessageRecord> =
        synchronized(lock) {
            val partitions =
                if (environmentId != null && principalId != null) {
                    listOf(OutboxPartitionEntry(environmentId, principalId))
                } else {
                    readPartitionIndexLocked()
                }
            partitions
                .flatMap { entry -> readOutboxMessagesLocked(entry.environmentId, entry.principalId) }
                .filter { row ->
                    row.serverId == serverId && (row.status == "pending" || row.status == "failed")
                }
                .sortedWith(compareBy<PendingOutboxMessageRecord> { it.createdAtMs }.thenBy { it.localId })
        }

    // -------------------------------------------------------------------------
    // Internal partition-keyed persistence helpers
    // -------------------------------------------------------------------------

    private fun mutatePendingSendsLocked(
        environmentId: String,
        principalId: String,
        transform: (PersistedThreadPendingSendRecord) -> PersistedThreadPendingSendRecord?,
    ): Long {
        val rows = readPendingSendsLocked(environmentId, principalId)
        if (rows.isEmpty()) return 0L
        var updatedCount = 0L
        val next = rows.map { row ->
            val replacement = transform(row)
            if (replacement != null) {
                updatedCount += 1L
                replacement
            } else {
                row
            }
        }
        if (updatedCount > 0L) {
            writePendingSendsLocked(environmentId, principalId, next)
        }
        return updatedCount
    }

    private fun deletePendingSendsLocked(
        environmentId: String,
        principalId: String,
        predicate: (PersistedThreadPendingSendRecord) -> Boolean,
    ): Long {
        val rows = readPendingSendsLocked(environmentId, principalId)
        if (rows.isEmpty()) return 0L
        val remaining = rows.filterNot(predicate)
        val deletedCount = (rows.size - remaining.size).toLong()
        if (deletedCount > 0L) {
            writePendingSendsLocked(environmentId, principalId, remaining)
        }
        return deletedCount
    }

    private fun readPendingSendsLocked(
        environmentId: String,
        principalId: String,
    ): List<PersistedThreadPendingSendRecord> {
        val raw = keyValueStore.getString(pendingSendsStorageKey(environmentId, principalId)) ?: return emptyList()
        return runCatching { json.decodeFromString<List<PersistedThreadPendingSendRecord>>(raw) }
            .getOrElse { emptyList() }
    }

    private fun writePendingSendsLocked(
        environmentId: String,
        principalId: String,
        rows: List<PersistedThreadPendingSendRecord>,
    ) {
        val storageKey = pendingSendsStorageKey(environmentId, principalId)
        if (rows.isEmpty()) {
            keyValueStore.putString(storageKey, null)
            prunePartitionIndexEntryIfEmptyLocked(environmentId, principalId)
        } else {
            ensurePartitionIndexedLocked(environmentId, principalId)
            keyValueStore.putString(storageKey, json.encodeToString(rows))
        }
    }

    private fun readOutboxMessagesLocked(
        environmentId: String,
        principalId: String,
    ): List<PendingOutboxMessageRecord> {
        val raw = keyValueStore.getString(outboxMessagesStorageKey(environmentId, principalId)) ?: return emptyList()
        return runCatching { json.decodeFromString<List<PendingOutboxMessageRecord>>(raw) }
            .getOrElse { emptyList() }
    }

    private fun writeOutboxMessagesLocked(
        environmentId: String,
        principalId: String,
        rows: List<PendingOutboxMessageRecord>,
    ) {
        val storageKey = outboxMessagesStorageKey(environmentId, principalId)
        if (rows.isEmpty()) {
            keyValueStore.putString(storageKey, null)
            prunePartitionIndexEntryIfEmptyLocked(environmentId, principalId)
        } else {
            ensurePartitionIndexedLocked(environmentId, principalId)
            keyValueStore.putString(storageKey, json.encodeToString(rows))
        }
    }

    private fun readPartitionIndexLocked(): List<OutboxPartitionEntry> {
        val raw = keyValueStore.getString(KEY_PARTITION_INDEX) ?: return emptyList()
        return runCatching { json.decodeFromString<List<OutboxPartitionEntry>>(raw) }
            .getOrElse { emptyList() }
    }

    private fun writePartitionIndexLocked(entries: List<OutboxPartitionEntry>) {
        if (entries.isEmpty()) {
            keyValueStore.putString(KEY_PARTITION_INDEX, null)
        } else {
            keyValueStore.putString(KEY_PARTITION_INDEX, json.encodeToString(entries))
        }
    }

    private fun ensurePartitionIndexedLocked(environmentId: String, principalId: String) {
        val entry = OutboxPartitionEntry(environmentId = environmentId, principalId = principalId)
        val current = readPartitionIndexLocked()
        if (entry !in current) {
            writePartitionIndexLocked(current + entry)
        }
    }

    private fun prunePartitionIndexEntryIfEmptyLocked(environmentId: String, principalId: String) {
        val hasPending = keyValueStore.getString(pendingSendsStorageKey(environmentId, principalId)) != null
        val hasOutbox = keyValueStore.getString(outboxMessagesStorageKey(environmentId, principalId)) != null
        if (!hasPending && !hasOutbox) {
            val current = readPartitionIndexLocked()
            val filtered = current.filterNot { it.environmentId == environmentId && it.principalId == principalId }
            if (filtered.size != current.size) {
                writePartitionIndexLocked(filtered)
            }
        }
    }

    companion object {
        private const val KEY_PARTITION_INDEX: String = "v1:partitions"
        private const val KEY_PENDING_PREFIX: String = "v1:pending"
        private const val KEY_OUTBOX_PREFIX: String = "v1:outbox"

        private val DefaultJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        private val PENDING_SEND_ORDER: Comparator<PersistedThreadPendingSendRecord> =
            compareBy<PersistedThreadPendingSendRecord> { it.createdAtMs }.thenBy { it.localId }

        internal fun pendingSendsStorageKey(environmentId: String, principalId: String): String =
            "$KEY_PENDING_PREFIX:${encodeKeySegment(environmentId)}:${encodeKeySegment(principalId)}"

        internal fun outboxMessagesStorageKey(environmentId: String, principalId: String): String =
            "$KEY_OUTBOX_PREFIX:${encodeKeySegment(environmentId)}:${encodeKeySegment(principalId)}"

        private fun encodeKeySegment(value: String): String =
            buildString(value.length) {
                value.forEach { ch ->
                    when {
                        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' ->
                            append(ch)
                        else -> {
                            append('%')
                            val hex = ch.code.toString(16).uppercase()
                            if (hex.length < 2) append('0')
                            append(hex)
                        }
                    }
                }
            }

        private fun PersistedThreadPendingSendRecord.matchesPrimaryKey(
            other: PersistedThreadPendingSendRecord,
        ): Boolean =
            environmentId == other.environmentId &&
                principalId == other.principalId &&
                serverId == other.serverId &&
                ownerScopeId == other.ownerScopeId &&
                authGeneration == other.authGeneration &&
                selectionGeneration == other.selectionGeneration &&
                routeInstanceKey == other.routeInstanceKey &&
                localId == other.localId

        private fun PersistedThreadPendingSendRecord.matchesRandomIdKey(
            other: PersistedThreadPendingSendRecord,
        ): Boolean =
            environmentId == other.environmentId &&
                principalId == other.principalId &&
                serverId == other.serverId &&
                ownerScopeId == other.ownerScopeId &&
                authGeneration == other.authGeneration &&
                selectionGeneration == other.selectionGeneration &&
                routeInstanceKey == other.routeInstanceKey &&
                randomId == other.randomId
    }
}

/**
 * One-time idempotent best-effort migration copying any legacy `outboxMessageEntity` and
 * `threadPendingSendEntity` rows from `slock_cache_v4.db` into the dedicated MMKV namespace
 * [RAFT_PENDING_OUTBOX_MMKV_NAMESPACE] (`slockPendingOutbox`), then removing the copied rows from
 * `slock_cache_v4.db`.
 */
@RaftCoreInternalApi
fun migrateLegacyOutboxFromCacheDatabase(
    cacheDatabase: RaftSqlDatabase,
    outboxStore: RaftPendingOutboxStore,
): LegacyOutboxMigrationResult {
    val legacyOutboxRows = cacheDatabase.queries.selectAllLegacyOutboxMessages().executeAsList()
    val legacyPendingSendRows = cacheDatabase.queries.selectAllLegacyThreadPendingSends().executeAsList()
    if (legacyOutboxRows.isEmpty() && legacyPendingSendRows.isEmpty()) {
        return LegacyOutboxMigrationResult(0, 0)
    }

    var migratedOutbox = 0
    var migratedPending = 0
    outboxStore.transactionBlocking {
        legacyOutboxRows.forEach { row ->
            val inserted = outboxStore.insertOutboxMessageIfAbsent(
                PendingOutboxMessageRecord(
                    localId = row.localId,
                    serverId = row.serverId,
                    channelId = row.channelId,
                    body = row.body,
                    attachmentIdsJson = row.attachmentIdsJson,
                    asTask = row.asTask,
                    status = row.status,
                    createdAtMs = row.createdAtMs,
                    lastErrorCode = row.lastErrorCode,
                ),
            )
            if (inserted) migratedOutbox += 1
        }
        legacyPendingSendRows.forEach { row ->
            val inserted = outboxStore.insertThreadPendingSendIfAbsent(
                PersistedThreadPendingSendRecord(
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
                ),
            )
            if (inserted) migratedPending += 1
        }
    }

    cacheDatabase.transactionBlocking {
        if (legacyOutboxRows.isNotEmpty()) queries.deleteAllLegacyOutboxMessages()
        if (legacyPendingSendRows.isNotEmpty()) queries.deleteAllLegacyThreadPendingSends()
    }

    return LegacyOutboxMigrationResult(
        migratedOutboxCount = migratedOutbox,
        migratedPendingSendCount = migratedPending,
    )
}
