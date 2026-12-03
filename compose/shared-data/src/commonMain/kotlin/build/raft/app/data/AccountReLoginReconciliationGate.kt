package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Unified Message Sync Engine Phase 1b (RFC v9 §6.3 Guardrail 3):
 * Tracks accounts that signed out while keeping their partitioned disk cache (`slock_cache_v4.db`)
 * so that upon same-account re-login, the app reconciles the server's authoritative channel list
 * against `syncCursorEntity` and cascade-evicts any revoked scopes & child threads BEFORE
 * displaying cached Home or Thread content for that server.
 *
 * Persisted in [RaftKeyValueStore] so the gate survives process death between sign-out and
 * re-login, while normal cold starts of an already-signed-in account stay instant.
 */
@RaftCoreInternalApi
class AccountReLoginReconciliationGate(
    private val keyValueStore: RaftKeyValueStore,
    private val json: Json = DefaultJson,
) {
    private val lock = SynchronizedObject()

    @Serializable
    private data class ReLoginRecord(
        val pendingSignOutReconcile: Boolean = false,
        val reconciledServerIds: Set<String> = emptySet(),
    )

    /**
     * Records that `(environmentId, principalId)` signed out while keeping its local disk cache.
     * On next sign-in of that same account, every server must reconcile its authoritative channel
     * list before cached Home/Thread rows may be displayed.
     */
    fun markSignedOut(environmentId: String, principalId: String) {
        val key = storageKey(environmentId, principalId) ?: return
        synchronized(lock) {
            writeRecordLocked(key, ReLoginRecord(pendingSignOutReconcile = true, reconciledServerIds = emptySet()))
        }
    }

    /**
     * Returns true while `(environmentId, serverId, principalId)` is waiting for post-re-login
     * authoritative channel-list reconciliation before any cached content may be displayed.
     */
    fun isReconciliationRequired(
        environmentId: String,
        serverId: String,
        principalId: String,
    ): Boolean {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return false
        val key = storageKey(environmentId, principalId) ?: return false
        return synchronized(lock) {
            val record = readRecordLocked(key) ?: return@synchronized false
            record.pendingSignOutReconcile && cleanServer !in record.reconciledServerIds
        }
    }

    /**
     * Marks [serverId] as reconciled after `reconcileServerVisibleScopes` has cascade-evicted all
     * revoked scopes and child threads for `(environmentId, serverId, principalId)`.
     */
    fun markServerReconciled(
        environmentId: String,
        serverId: String,
        principalId: String,
    ) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val key = storageKey(environmentId, principalId) ?: return
        synchronized(lock) {
            val record = readRecordLocked(key) ?: return@synchronized
            if (!record.pendingSignOutReconcile) return@synchronized
            if (cleanServer in record.reconciledServerIds) return@synchronized
            writeRecordLocked(
                key,
                record.copy(reconciledServerIds = record.reconciledServerIds + cleanServer),
            )
        }
    }

    /** Clears reconciliation state when an account's local cache is explicitly wiped. */
    fun clearForAccount(environmentId: String, principalId: String) {
        val key = storageKey(environmentId, principalId) ?: return
        synchronized(lock) {
            keyValueStore.putString(key, null)
        }
    }

    private fun readRecordLocked(key: String): ReLoginRecord? {
        val raw = keyValueStore.getString(key) ?: return null
        return runCatching { json.decodeFromString<ReLoginRecord>(raw) }.getOrNull()
    }

    private fun writeRecordLocked(key: String, record: ReLoginRecord) {
        keyValueStore.putString(key, json.encodeToString(record))
    }

    private fun storageKey(environmentId: String, principalId: String): String? {
        val env = environmentId.trim().takeIf { it.isNotEmpty() } ?: return null
        val principal = principalId.trim().takeIf { it.isNotEmpty() } ?: return null
        return "$KEY_PREFIX:${encodeSegment(env)}:${encodeSegment(principal)}"
    }

    companion object {
        private const val KEY_PREFIX: String = "raft_relogin_reconcile_v1"

        private val DefaultJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        private fun encodeSegment(value: String): String =
            buildString(value.length) {
                value.forEach { ch ->
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.') {
                        append(ch)
                    } else {
                        append('%')
                        val hex = ch.code.toString(16).uppercase()
                        if (hex.length < 2) append('0')
                        append(hex)
                    }
                }
            }
    }
}
