package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// Local learned-term candidates for the personal dictation dictionary (#wg-live:#47, Tenny-approved
// option A): counting is local only; a term is uploaded only once it was corrected twice, and then
// silently (artin 12-02: no confirm chip). Per (userId, serverId) the device keeps only
// {normalizedTerm, displayTerm, count, firstSeenAt, lastSeenAt, dismissedUntil}: no sentences, no
// misheard forms, no channel. At most 100 entries per scope (least recently seen go first), dropped
// 14 days after they were last seen unless a suppression is still running. A term the user deletes
// in Settings rests 90 days account-wide (the `userId|*` scope) so it is not learned straight back.
// Cleared on sign-out, when auto-learn is turned off and when the dictionary is cleared.

@RaftCoreInternalApi const val VOICE_DICTATION_CANDIDATES_MAX_PER_SCOPE: Int = 100
@RaftCoreInternalApi const val VOICE_DICTATION_CANDIDATE_TTL_MS: Long = 14L * 24 * 60 * 60 * 1000

/** A term is added once it was learned this many times. */
@RaftCoreInternalApi const val VOICE_DICTATION_CANDIDATE_LEARN_COUNT: Int = 2

/** A term the user deleted in Settings is not learned again for 90 days (web, Kate 12-02). */
@RaftCoreInternalApi const val VOICE_DICTATION_CANDIDATE_DELETED_COOLDOWN_MS: Long = 90L * 24 * 60 * 60 * 1000

/** The scope suffix of account-wide suppressions (terms deleted in Settings). */
private const val ACCOUNT_WIDE_SCOPE = "*"

/** Storage key; one JSON map from scope ("userId|serverId") to its candidates. */
internal const val VOICE_DICTATION_CANDIDATES_STORAGE_KEY: String = "voiceDictation:dictionaryCandidates:v1"

@RaftCoreInternalApi
@Serializable
data class VoiceDictationDictionaryCandidateRecord(
    val normalizedTerm: String,
    val displayTerm: String,
    val count: Int,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val dismissedUntil: Long = 0L,
)

/** One lock for every instance: they all read and write the same preference key. */
private val candidatesLock = SynchronizedObject()

private val candidatesJson = Json { ignoreUnknownKeys = true }

private val candidatesSerializer =
    MapSerializer(String.serializer(), ListSerializer(VoiceDictationDictionaryCandidateRecord.serializer()))

@RaftCoreInternalApi
class VoiceDictationDictionaryCandidateStore(
    private val store: SharedPreferenceStore,
    private val nowMillis: () -> Long = ::raftNowEpochMillis,
) {
    private val lock = candidatesLock

    /**
     * Counts one sighting of each of [candidates] (one sent message) in the (userId, serverId)
     * scope and returns those to add now: count reached [VOICE_DICTATION_CANDIDATE_LEARN_COUNT]
     * and no suppression running. A term deleted in Settings within 90 days is not counted.
     */
    fun record(
        userId: String,
        serverId: String,
        candidates: List<VoiceDictationDictionaryCandidate>,
    ): List<VoiceDictationDictionaryCandidateRecord> {
        if (candidates.isEmpty()) return emptyList()
        val now = nowMillis()
        return synchronized(lock) {
            val all = readAll()
            val key = scopeKey(userId, serverId)
            val deleted = prune(all[scopeKey(userId, ACCOUNT_WIDE_SCOPE)].orEmpty(), now).filter { it.dismissedUntil > now }.mapTo(HashSet()) { it.normalizedTerm }
            val counted = candidates.filterNot { it.normalizedTerm in deleted }
            if (counted.isEmpty()) return@synchronized emptyList()
            val byTerm = prune(all[key].orEmpty(), now).associateByTo(LinkedHashMap()) { it.normalizedTerm }
            for (candidate in counted) {
                val existing = byTerm[candidate.normalizedTerm]
                byTerm[candidate.normalizedTerm] =
                    existing?.copy(displayTerm = candidate.term, count = existing.count + 1, lastSeenAt = now)
                        ?: VoiceDictationDictionaryCandidateRecord(
                            normalizedTerm = candidate.normalizedTerm,
                            displayTerm = candidate.term,
                            count = 1,
                            firstSeenAt = now,
                            lastSeenAt = now,
                        )
            }
            val kept = capByRecency(byTerm.values.toList())
            writeAll(all + (key to kept))
            counted.mapNotNull { candidate ->
                kept.firstOrNull { it.normalizedTerm == candidate.normalizedTerm }
                    ?.takeIf { it.count >= VOICE_DICTATION_CANDIDATE_LEARN_COUNT && it.dismissedUntil <= now }
            }
        }
    }

    /**
     * The term was added (learned or by hand), or its learned add failed and is not retried: its
     * local count goes ([serverId] null: in every scope of [userId], deletion cooldowns kept).
     */
    fun remove(userId: String, serverId: String?, normalizedTerm: String) {
        mutateUser(userId, serverId) { records -> records.filterNot { it.normalizedTerm == normalizedTerm && it.dismissedUntil <= nowMillis() } }
    }

    /**
     * The user deleted [normalizedTerm] in Settings: its counts go everywhere and it is not learned
     * again for [durationMs] (90 days), whichever server it comes up on.
     */
    fun suppressDeleted(userId: String, normalizedTerm: String, displayTerm: String, durationMs: Long = VOICE_DICTATION_CANDIDATE_DELETED_COOLDOWN_MS) {
        val now = nowMillis()
        synchronized(lock) {
            val all = readAll()
            val wideKey = scopeKey(userId, ACCOUNT_WIDE_SCOPE)
            val prefix = "${userId.trim()}|"
            val next = all.toMutableMap()
            for (key in all.keys.filter { it.startsWith(prefix) && it != wideKey }) {
                next[key] = prune(all[key].orEmpty(), now).filterNot { it.normalizedTerm == normalizedTerm }
            }
            val rest = prune(all[wideKey].orEmpty(), now).filterNot { it.normalizedTerm == normalizedTerm }
            next[wideKey] =
                capByRecency(
                    rest +
                        VoiceDictationDictionaryCandidateRecord(
                            normalizedTerm = normalizedTerm,
                            displayTerm = displayTerm,
                            count = 0,
                            firstSeenAt = now,
                            lastSeenAt = now,
                            dismissedUntil = now + durationMs,
                        ),
                )
            writeAll(next)
        }
    }

    /** Whether [normalizedTerm] rests after a deletion in Settings (tests and diagnostics). */
    fun isDeletedRecently(userId: String, normalizedTerm: String): Boolean =
        synchronized(lock) {
            val now = nowMillis()
            readAll()[scopeKey(userId, ACCOUNT_WIDE_SCOPE)].orEmpty().any { it.normalizedTerm == normalizedTerm && it.dismissedUntil > now }
        }

    /** Every scope of [userId] (auto-learn turned off, dictionary cleared). */
    fun clearUser(userId: String) {
        synchronized(lock) {
            val prefix = "${userId.trim()}|"
            val all = readAll()
            if (all.keys.any { it.startsWith(prefix) }) writeAll(all.filterKeys { !it.startsWith(prefix) })
        }
    }

    /**
     * Every scope that is not [userId]'s (a session for [userId] was established, or the process
     * started with it); with no [userId], every scope.
     */
    fun retainOnlyUser(userId: String?) {
        val prefix = userId?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it|" } ?: return clearAll()
        synchronized(lock) {
            val all = readAll()
            if (all.keys.any { !it.startsWith(prefix) }) writeAll(all.filterKeys { it.startsWith(prefix) })
        }
    }

    /** Every account on this device (sign-out). */
    fun clearAll() {
        synchronized(lock) { store.putString(VOICE_DICTATION_CANDIDATES_STORAGE_KEY, null) }
    }

    /** The scope's live candidates (tests and diagnostics; never the text in logs). */
    fun snapshot(userId: String, serverId: String): List<VoiceDictationDictionaryCandidateRecord> =
        synchronized(lock) { prune(readAll()[scopeKey(userId, serverId)].orEmpty(), nowMillis()) }

    private fun mutateUser(
        userId: String,
        serverId: String?,
        transform: (List<VoiceDictationDictionaryCandidateRecord>) -> List<VoiceDictationDictionaryCandidateRecord>,
    ) {
        synchronized(lock) {
            val now = nowMillis()
            val all = readAll()
            val keys =
                if (serverId != null) {
                    listOf(scopeKey(userId, serverId)).filter { it in all }
                } else {
                    all.keys.filter { it.startsWith("${userId.trim()}|") }
                }
            if (keys.isEmpty()) return
            val next = all.toMutableMap()
            for (key in keys) {
                val records = transform(prune(all[key].orEmpty(), now))
                if (records.isEmpty()) next.remove(key) else next[key] = records
            }
            writeAll(next)
        }
    }

    private fun prune(records: List<VoiceDictationDictionaryCandidateRecord>, now: Long): List<VoiceDictationDictionaryCandidateRecord> =
        records.filter { now - it.lastSeenAt <= VOICE_DICTATION_CANDIDATE_TTL_MS || it.dismissedUntil > now }

    private fun capByRecency(records: List<VoiceDictationDictionaryCandidateRecord>): List<VoiceDictationDictionaryCandidateRecord> =
        if (records.size <= VOICE_DICTATION_CANDIDATES_MAX_PER_SCOPE) {
            records
        } else {
            records.sortedByDescending { it.lastSeenAt }.take(VOICE_DICTATION_CANDIDATES_MAX_PER_SCOPE)
        }

    private fun readAll(): Map<String, List<VoiceDictationDictionaryCandidateRecord>> =
        store.getString(VOICE_DICTATION_CANDIDATES_STORAGE_KEY)
            ?.let { raw -> runCatching { candidatesJson.decodeFromString(candidatesSerializer, raw) }.getOrNull() }
            .orEmpty()

    private fun writeAll(all: Map<String, List<VoiceDictationDictionaryCandidateRecord>>) {
        val nonEmpty = all.filterValues { it.isNotEmpty() }
        store.putString(
            VOICE_DICTATION_CANDIDATES_STORAGE_KEY,
            if (nonEmpty.isEmpty()) null else candidatesJson.encodeToString(candidatesSerializer, nonEmpty),
        )
    }

    private fun scopeKey(userId: String, serverId: String): String = "${userId.trim()}|${serverId.trim().lowercase()}"
}

/**
 * Keeps the device's learned candidates to the signed-in account, whether or not the dictionary
 * store exists in this process: at start (once subscribed) and on every new session, other
 * accounts' candidates go; on sign-out, all of them.
 */
@RaftCoreInternalApi
fun CoroutineScope.purgeVoiceDictationCandidatesOnAuth(
    preferences: SharedPreferenceStore,
    events: SharedFlow<AuthSessionEvent>,
    currentUserId: suspend () -> String?,
): Job =
    launch {
        val candidates = VoiceDictationDictionaryCandidateStore(preferences)
        events
            .onSubscription { candidates.retainOnlyUser(currentUserId()) }
            .collect { event ->
                when (event) {
                    is AuthSessionEvent.Authenticated -> candidates.retainOnlyUser(currentUserId())
                    is AuthSessionEvent.Cleared -> candidates.clearAll()
                    is AuthSessionEvent.BindingMetadataChanged, is AuthSessionEvent.TokensRotated -> Unit
                }
            }
    }

/** Storage key; a JSON list of the account ids that answered the learning notice on this device. */
internal const val VOICE_DICTATION_NOTICE_SEEN_STORAGE_KEY: String = "voiceDictation:dictionaryNoticeSeen:v1"

private val noticeSeenSerializer = ListSerializer(String.serializer())

/**
 * The one-time "dictation learns words you correct twice" notice, per account on this device: seen
 * once the person tapped × or Open settings on it. Kept across sign-out (it is not learning data).
 */
@RaftCoreInternalApi
class VoiceDictationDictionaryNoticeSeenStore(private val store: SharedPreferenceStore) {
    fun isSeen(userId: String): Boolean = synchronized(candidatesLock) { userId.trim() in read() }

    fun markSeen(userId: String) {
        val id = userId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(candidatesLock) {
            val seen = read()
            if (id !in seen) store.putString(VOICE_DICTATION_NOTICE_SEEN_STORAGE_KEY, candidatesJson.encodeToString(noticeSeenSerializer, (seen + id).takeLast(20)))
        }
    }

    private fun read(): List<String> =
        store.getString(VOICE_DICTATION_NOTICE_SEEN_STORAGE_KEY)
            ?.let { raw -> runCatching { candidatesJson.decodeFromString(noticeSeenSerializer, raw) }.getOrNull() }
            .orEmpty()
}
