package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Home notification-center id of the "A password was added" notice (`botiverse/slock #19756`,
 * web `useFirstPasswordNotification`).
 */
@RaftCoreInternalApi const val FIRST_PASSWORD_HOME_NOTIFICATION_ID: String = "first-password-set"

/**
 * State-fingerprint dismissal key for a first-password notice (web
 * `useFirstPasswordNotification.tsx`: `` `first-password-set:${setAt}` ``).
 */
@RaftCoreInternalApi fun firstPasswordDismissalKey(setAt: String): String? =
    setAt.trim().takeIf { it.isNotEmpty() }?.let { "$FIRST_PASSWORD_HOME_NOTIFICATION_ID:$it" }

private const val FIRST_PASSWORD_DISMISSED_PREFIX = "home_first_password_notice_dismissed_v1:"
private const val FIRST_PASSWORD_DISMISSED_MAX_KEYS = 20

private val firstPasswordDismissalJson = Json { ignoreUnknownKeys = true }

/**
 * Persists local dismissal of the first-password security notice per account and `firstPasswordSetAt`
 * fingerprint (`first-password-set:<setAt>`), backed by [SharedPreferenceStore].
 *
 * Unlike `SharedHomeStore`'s in-memory `dismissedLocalNotificationIds`, a dismissal written here
 * survives process restarts and server switches, stays isolated per account id, and resurfaces if
 * the server ever reports a different `firstPasswordSetAt`.
 */
@RaftCoreInternalApi
class FirstPasswordNoticeDismissalStore(
    private val defaultStoreProvider: () -> SharedPreferenceStore = ::raftSharedPreferenceStore,
) {
    private val lock = SynchronizedObject()
    private var storeOverride: SharedPreferenceStore? = null
    private val fallbackValues = mutableMapOf<String, String>()
    private val fallbackStore =
        object : SharedPreferenceStore {
            override fun getString(key: String): String? = fallbackValues[key]
            override fun putString(key: String, value: String?) {
                if (value == null) fallbackValues.remove(key) else fallbackValues[key] = value
            }
        }
    // Cleared in-process after Settings > Account changes the password (before the next /auth/me lands).
    private val clearedInMemoryByAccount = mutableMapOf<String, MutableSet<String>>()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private fun store(): SharedPreferenceStore =
        synchronized(lock) {
            storeOverride ?: runCatching { defaultStoreProvider() }.getOrElse { fallbackStore }
        }

    fun isDismissed(accountId: String?, setAt: String?): Boolean {
        val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val dismissalKey = setAt?.let(::firstPasswordDismissalKey) ?: return false
        synchronized(lock) {
            if (clearedInMemoryByAccount[cleanAccountId]?.contains(dismissalKey) == true) return true
            return readPersistedKeysLocked(store(), cleanAccountId).contains(dismissalKey)
        }
    }

    fun dismiss(accountId: String?, setAt: String?) {
        val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val dismissalKey = setAt?.let(::firstPasswordDismissalKey) ?: return
        val changed =
            synchronized(lock) {
                val backing = store()
                val existing = readPersistedKeysLocked(backing, cleanAccountId)
                if (dismissalKey in existing) {
                    false
                } else {
                    val updated = (existing + dismissalKey).takeLast(FIRST_PASSWORD_DISMISSED_MAX_KEYS)
                    writePersistedKeysLocked(backing, cleanAccountId, updated)
                    true
                }
            }
        if (changed) {
            _revision.update { it + 1L }
        }
    }

    /**
     * Drops the active first-password notice immediately after the person changes their password
     * in-app (server `firstPasswordNoticeAt` clears as soon as `passwordCredentialEstablishedAt`
     * moves, so the notice should vanish without waiting for the next `/auth/me`).
     */
    fun clearAfterPasswordChange(accountId: String?, setAt: String?) {
        val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val dismissalKey = setAt?.let(::firstPasswordDismissalKey) ?: return
        val changed =
            synchronized(lock) {
                clearedInMemoryByAccount.getOrPut(cleanAccountId) { mutableSetOf() }.add(dismissalKey)
            }
        if (changed) {
            _revision.update { it + 1L }
        }
    }

    fun resetForTest(store: SharedPreferenceStore? = null) {
        synchronized(lock) {
            storeOverride = store
            fallbackValues.clear()
            clearedInMemoryByAccount.clear()
        }
        _revision.update { it + 1L }
    }

    private fun storageKey(accountId: String): String = FIRST_PASSWORD_DISMISSED_PREFIX + accountId

    private fun readPersistedKeysLocked(backing: SharedPreferenceStore, accountId: String): List<String> {
        val raw = backing.getString(storageKey(accountId))?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return runCatching {
            firstPasswordDismissalJson.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrElse { emptyList() }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
    }

    private fun writePersistedKeysLocked(backing: SharedPreferenceStore, accountId: String, keys: List<String>) {
        runCatching {
            val encoded = firstPasswordDismissalJson.encodeToString(ListSerializer(String.serializer()), keys)
            backing.putString(storageKey(accountId), encoded)
        }
    }
}

@RaftCoreInternalApi
object FirstPasswordNoticeDismissalRuntime {
    private val defaultInstance = FirstPasswordNoticeDismissalStore()

    fun defaultStore(): FirstPasswordNoticeDismissalStore = defaultInstance

    fun resetForTest(store: SharedPreferenceStore? = null) = defaultInstance.resetForTest(store)
}
