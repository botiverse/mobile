package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Loaded state of the account's dictionary. */
@RaftCoreInternalApi
data class VoiceDictationDictionaryState(
    /** The account it was read for; another account's state is never shown. */
    val userId: String? = null,
    val snapshot: VoiceDictationDictionarySnapshot? = null,
    val loading: Boolean = false,
    /** The last read failed; [snapshot] keeps what was there before. */
    val loadFailure: VoiceDictationDictionaryFailure? = null,
    /** Entry ids being deleted. */
    val deletingIds: Set<String> = emptySet(),
    val adding: Boolean = false,
    val clearing: Boolean = false,
    val savingSettings: Boolean = false,
) {
    val hasEntries: Boolean get() = snapshot?.entries?.isNotEmpty() == true
}

/** The conversation a dictation ended in and its send went to. */
@RaftCoreInternalApi
data class VoiceDictationDictionaryTarget(
    val serverId: String,
    val channelId: String?,
    val threadId: String?,
) {
    companion object {
        /** Null without a server. */
        fun of(serverId: String?, channelId: String?, threadId: String?): VoiceDictationDictionaryTarget? {
            val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return VoiceDictationDictionaryTarget(server, channelId?.trim()?.takeIf { it.isNotEmpty() }, threadId?.trim()?.takeIf { it.isNotEmpty() })
        }
    }
}

/** The one-time "dictation learns from your edits" notice, for [userId]. */
@RaftCoreInternalApi
data class VoiceDictationDictionaryNotice(val userId: String)

/**
 * The account's personal dictation dictionary and its local learning (#wg-live:#47). Settings
 * reads and edits it; the composer hands it one (dictation-end snapshot, sent text) pair per send.
 * Neither text leaves the device: only a term corrected twice is posted, silently (artin 12-02).
 */
@RaftCoreInternalApi
class SharedVoiceDictationDictionaryStore(
    private val api: VoiceDictationDictionaryApi,
    private val candidates: VoiceDictationDictionaryCandidateStore,
    private val featureFlags: SharedServerFeatureFlags,
    private val currentUserId: suspend () -> String?,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {},
    /** Which accounts answered the one-time learning notice on this device. */
    private val noticeSeen: VoiceDictationDictionaryNoticeSeenStore? = null,
    /** Learning runs only while `RAFT_PRIVACY_MODE` is explicitly off (web `privacyMode === "off"`). */
    private val privacyAllowsLearning: () -> Boolean = { RaftTelemetryPrivacy.state.value == RaftPrivacyMode.Off },
    /** The dictionary flag for one server (the evaluated per-server flags). */
    private val flagLookup: (ServerId) -> Boolean = { featureFlags.isEnabled(it, VOICE_DICTATION_DICTIONARY_FEATURE_FLAG_KEY) },
) {
    private val mutableState = MutableStateFlow(VoiceDictationDictionaryState())
    val state: StateFlow<VoiceDictationDictionaryState> = mutableState.asStateFlow()

    private val mutableNotice = MutableStateFlow<VoiceDictationDictionaryNotice?>(null)

    /** The one-time learning notice to show above the composer, or null. */
    val notice: StateFlow<VoiceDictationDictionaryNotice?> = mutableNotice.asStateFlow()

    private val loadMutex = Mutex()
    private var loadJob: Job? = null

    /** Whether the flag is on for [serverId]. */
    fun flagEnabled(serverId: String?): Boolean =
        serverId?.trim()?.takeIf { it.isNotEmpty() }?.let { flagLookup(ServerId(it)) } == true

    /**
     * The server to send with `POST` / `PATCH` so the server evaluates the flag where the app found
     * it on: [preferred] (the current server) first, else any of [others]; null when none.
     */
    fun flagServerId(preferred: String?, others: Collection<String> = emptyList()): String? =
        (listOfNotNull(preferred) + others).map(String::trim).filter(String::isNotEmpty).distinct().firstOrNull(::flagEnabled)

    /** Reads the dictionary (single-flight). [force] re-reads even when already loaded for this account. */
    fun load(priority: DataRequestPriority = DataRequestPriority.Visible, force: Boolean = false) {
        if (loadJob?.isActive == true) return
        loadJob = scope.launch { loadNow(priority, force) }
    }

    private suspend fun loadNow(priority: DataRequestPriority, force: Boolean) {
        loadMutex.withLock {
            val userId = currentUserId()?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val current = mutableState.value
            if (!force && current.userId == userId && current.snapshot != null) return
            mutableState.update { if (it.userId == userId) it.copy(loading = true) else VoiceDictationDictionaryState(userId = userId, loading = true) }
            when (val result = api.load(priority)) {
                is VoiceDictationDictionaryResult.Ok -> {
                    mutableState.update { it.copy(userId = userId, snapshot = result.value, loading = false, loadFailure = null) }
                    // Auto-learn turned off elsewhere (web, another device): this device's candidates go too.
                    if (!result.value.settings.autoLearnEnabled) forgetLearning(userId)
                }
                is VoiceDictationDictionaryResult.Err -> {
                    logger("voice_dictionary_load_failed code=${result.failure.diagnosticCode()}")
                    mutableState.update { it.copy(loading = false, loadFailure = result.failure) }
                }
            }
        }
    }

    /** Adds [term] by hand (validated by the caller with the loaded limits). */
    suspend fun add(term: String, source: String, flagServerId: String?): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> {
        mutableState.update { it.copy(adding = true) }
        val result = api.upsert(term = term, source = source, flagServerId = flagServerId?.let(::ServerId))
        mutableState.update { state ->
            val next = state.copy(adding = false)
            if (result is VoiceDictationDictionaryResult.Ok) next.withEntry(result.value.entry) else next
        }
        if (result is VoiceDictationDictionaryResult.Ok) {
            currentUserId()?.let { userId ->
                candidates.remove(userId, serverId = null, normalizedTerm = normalizeVoiceDictationDictionaryKey(result.value.entry.term))
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
            }
        } else if (result is VoiceDictationDictionaryResult.Err) {
            logger("voice_dictionary_add_failed source=$source code=${result.failure.diagnosticCode()}")
        }
        return result
    }

    /** Deletes one entry; its term is then not learned again for 90 days (web, Kate 12-02). */
    suspend fun delete(entryId: String): VoiceDictationDictionaryResult<Unit> {
        val term = mutableState.value.snapshot?.entries?.firstOrNull { it.id == entryId }?.term
        mutableState.update { it.copy(deletingIds = it.deletingIds + entryId) }
        val result = api.delete(entryId)
        val gone = result is VoiceDictationDictionaryResult.Ok ||
            (result as? VoiceDictationDictionaryResult.Err)?.failure is VoiceDictationDictionaryFailure.NotFound
        mutableState.update { state ->
            val next = state.copy(deletingIds = state.deletingIds - entryId)
            if (gone) next.withoutEntry(entryId) else next
        }
        if (gone && term != null) {
            currentUserId()?.trim()?.takeIf { it.isNotEmpty() }?.let { userId ->
                candidates.suppressDeleted(userId, normalizeVoiceDictationDictionaryKey(term), term)
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
            }
        } else if (gone) {
            currentUserId()?.trim()?.takeIf { it.isNotEmpty() }?.let { userId ->
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
            }
        }
        if (!gone && result is VoiceDictationDictionaryResult.Err) logger("voice_dictionary_delete_failed code=${result.failure.diagnosticCode()}")
        return if (gone) VoiceDictationDictionaryResult.Ok(Unit) else result
    }

    /** Clears every entry; the local learned candidates go too. */
    suspend fun clear(): VoiceDictationDictionaryResult<Unit> {
        mutableState.update { it.copy(clearing = true) }
        val result = api.clear()
        mutableState.update { state ->
            val next = state.copy(clearing = false)
            if (result is VoiceDictationDictionaryResult.Ok) next.copy(snapshot = next.snapshot?.copy(entries = emptyList())) else next
        }
        if (result is VoiceDictationDictionaryResult.Ok) {
            currentUserId()?.let { userId ->
                candidates.clearUser(userId)
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
            }
        } else if (result is VoiceDictationDictionaryResult.Err) {
            logger("voice_dictionary_clear_failed code=${result.failure.diagnosticCode()}")
        }
        return result
    }

    /** `PATCH /settings`; turning auto-learn off drops the local learned candidates. */
    suspend fun updateSettings(
        enabled: Boolean? = null,
        autoLearnEnabled: Boolean? = null,
        flagServerId: String?,
    ): VoiceDictationDictionaryResult<VoiceDictationDictionarySettings> {
        mutableState.update { it.copy(savingSettings = true) }
        val result = api.patchSettings(enabled = enabled, autoLearnEnabled = autoLearnEnabled, flagServerId = flagServerId?.let(::ServerId))
        mutableState.update { state ->
            val next = state.copy(savingSettings = false)
            if (result is VoiceDictationDictionaryResult.Ok) next.copy(snapshot = next.snapshot?.copy(settings = result.value)) else next
        }
        if (result is VoiceDictationDictionaryResult.Ok) {
            currentUserId()?.let { userId ->
                if (!result.value.autoLearnEnabled) forgetLearning(userId)
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
            }
        } else if (result is VoiceDictationDictionaryResult.Err) {
            logger("voice_dictionary_settings_failed code=${result.failure.diagnosticCode()}")
        }
        return result
    }

    /**
     * One actual send after a dictation on [target]: diffs [dictatedSnapshot] (the composer right
     * after dictation ended) against [sentText] once and counts the extracted terms locally. Runs
     * only with the flag on, auto-learn on and privacy mode off (web
     * `useComposerVoiceDictation.reportSubmitted`, slock #17802). A term counted twice is added
     * silently as `learned` (artin 12-02: no confirm chip, no toast).
     */
    fun learnFromSend(target: VoiceDictationDictionaryTarget, dictatedSnapshot: String, sentText: String) {
        val serverId = target.serverId
        if (!flagEnabled(serverId) || !privacyAllowsLearning()) return
        scope.launch {
            val userId = currentUserId()?.trim()?.takeIf { it.isNotEmpty() } ?: return@launch
            loadNow(DataRequestPriority.Background, force = false)
            val state = mutableState.value
            val snapshot = state.snapshot?.takeIf { state.userId == userId } ?: return@launch
            if (!snapshot.settings.autoLearnEnabled || !privacyAllowsLearning()) return@launch
            val extracted =
                extractVoiceDictationDictionaryCandidates(
                    dictatedText = dictatedSnapshot,
                    sentText = sentText,
                    existingTerms = snapshot.entries.map { it.term },
                )
            // The load suspended: a user switch meanwhile already purged this account's candidates.
            if (!isCurrentUser(userId)) return@launch
            val ready = candidates.record(userId, serverId, extracted)
            logger("voice_dictionary_learn extracted=${extracted.size} ready=${ready.size}")
            for (record in ready) {
                if (!isCurrentUser(userId) || !learnSilently(userId, serverId, record)) break
            }
        }
    }

    private suspend fun isCurrentUser(userId: String): Boolean = currentUserId()?.trim() == userId

    /**
     * `POST {term, source:"learned"}` with no UI. Any failure drops the term locally without a
     * retry and without telling the user (web, Kate 12-02); `409 auto_learn_disabled` (turned off
     * elsewhere) also forgets all learning and syncs the toggle off. False: stop learning now.
     */
    private suspend fun learnSilently(userId: String, serverId: String, record: VoiceDictationDictionaryCandidateRecord): Boolean {
        val result = api.upsert(term = record.displayTerm, source = VOICE_DICTATION_DICTIONARY_SOURCE_LEARNED, flagServerId = ServerId(serverId))
        when (result) {
            is VoiceDictationDictionaryResult.Ok -> {
                mutableState.update { if (it.userId == userId) it.withEntry(result.value.entry) else it }
                candidates.remove(userId, serverId = null, normalizedTerm = record.normalizedTerm)
                VoiceDictationReusablePoolRegistry.invalidateUser(userId, "dictionary_updated")
                logger("voice_dictionary_learned created=${result.value.created}")
            }
            is VoiceDictationDictionaryResult.Err -> {
                logger("voice_dictionary_learn_dropped code=${result.failure.diagnosticCode()}")
                if (result.failure is VoiceDictationDictionaryFailure.AutoLearnDisabled) {
                    mutableState.update { state ->
                        if (state.userId != userId) return@update state
                        state.copy(snapshot = state.snapshot?.let { it.copy(settings = it.settings.copy(autoLearnEnabled = false)) })
                    }
                    forgetLearning(userId)
                    return false
                }
                candidates.remove(userId, serverId = serverId, normalizedTerm = record.normalizedTerm)
            }
        }
        return true
    }

    /**
     * The voice button was pressed in a composer on [serverId]: the first time with the flag on and
     * learning active, the one-time notice is raised. It stays until answered ([answerNotice]).
     */
    fun onVoiceButtonPressed(serverId: String?) {
        val seen = noticeSeen ?: return
        if (mutableNotice.value != null || !flagEnabled(serverId) || !privacyAllowsLearning()) return
        scope.launch {
            val userId = currentUserId()?.trim()?.takeIf { it.isNotEmpty() } ?: return@launch
            if (seen.isSeen(userId)) {
                logger("voice_dictionary_notice_already_seen stage=pre_load")
                return@launch
            }
            loadNow(DataRequestPriority.Background, force = false)
            // Re-check after suspending on loadNow: the person may have dismissed the notice or
            // opened Settings › Voice dictation while the dictionary load was in flight.
            if (seen.isSeen(userId)) {
                logger("voice_dictionary_notice_already_seen stage=post_load")
                return@launch
            }
            val state = mutableState.value
            val snapshot = state.snapshot?.takeIf { state.userId == userId } ?: return@launch
            if (!snapshot.settings.autoLearnEnabled) return@launch
            var raised = false
            mutableNotice.update { existing ->
                if (existing == null) {
                    raised = true
                    VoiceDictationDictionaryNotice(userId)
                } else {
                    existing
                }
            }
            if (raised) logger("voice_dictionary_notice_shown")
        }
    }

    /**
     * The person tapped Dismiss or Open settings on a notice they saw: it is not shown again to
     * them on this device. Being covered by a higher-priority banner never calls this.
     */
    fun answerNotice(notice: VoiceDictationDictionaryNotice, source: String = "dismiss") {
        noticeSeen?.markSeen(notice.userId)
        val persisted = noticeSeen?.isSeen(notice.userId) == true
        logger("voice_dictionary_notice_answered source=$source persisted=$persisted")
        mutableNotice.update { if (it == notice) null else it }
    }

    /**
     * Opening Settings › Voice dictation shows the person where the personal dictionary lives, so
     * the one-time composer notice is marked seen (and cleared if currently raised) for [userId].
     */
    fun markNoticeSeenFromSettings(userId: String) {
        val clean = userId.trim().takeIf { it.isNotEmpty() } ?: return
        val seen = noticeSeen ?: return
        if (!seen.isSeen(clean)) {
            seen.markSeen(clean)
            logger("voice_dictionary_notice_answered source=settings_page persisted=${seen.isSeen(clean)}")
        }
        mutableNotice.update { if (it?.userId == clean) null else it }
    }

    /** Records whether tapping Open settings on the notice opened Settings › Voice dictation. */
    fun logNoticeOpenSettingsResult(opened: Boolean) {
        logger("voice_dictionary_notice_open_settings opened=$opened")
    }

    /** Auto-learn is off (here, elsewhere, or the server said so): local learning and its notice go. */
    private fun forgetLearning(userId: String) {
        candidates.clearUser(userId)
        mutableNotice.update { if (it?.userId == userId) null else it }
    }

    /**
     * A session was established: every other person's learned candidates go, whether or not this
     * store loaded anything yet; when it held another person, their dictionary and notice go too.
     */
    fun onAuthenticated(userId: String?) {
        val next = userId?.trim()?.takeIf { it.isNotEmpty() }
        candidates.retainOnlyUser(next)
        mutableNotice.update { if (it?.userId == next) it else null }
        val previous = mutableState.value.userId
        if (previous == null || previous == next) return
        loadJob?.cancel()
        mutableState.value = VoiceDictationDictionaryState()
    }

    /** Sign-out: nothing of the previous account stays in memory or on the device. */
    fun onSignedOut() {
        loadJob?.cancel()
        mutableState.value = VoiceDictationDictionaryState()
        mutableNotice.value = null
        candidates.clearAll()
    }

    private fun VoiceDictationDictionaryState.withEntry(entry: VoiceDictationDictionaryEntry): VoiceDictationDictionaryState {
        val current = snapshot ?: return this
        return copy(snapshot = current.copy(entries = listOf(entry) + current.entries.filterNot { it.id == entry.id }))
    }

    private fun VoiceDictationDictionaryState.withoutEntry(entryId: String): VoiceDictationDictionaryState {
        val current = snapshot ?: return this
        return copy(snapshot = current.copy(entries = current.entries.filterNot { it.id == entryId }))
    }
}

private fun VoiceDictationDictionaryFailure.diagnosticCode(): String =
    when (this) {
        is VoiceDictationDictionaryFailure.InvalidTerm -> "invalid_term:${reason.wire}"
        is VoiceDictationDictionaryFailure.LimitReached -> "dictionary_limit_reached"
        is VoiceDictationDictionaryFailure.AutoLearnDisabled -> "auto_learn_disabled"
        is VoiceDictationDictionaryFailure.Disabled -> "voice_dictation_dictionary_disabled"
        is VoiceDictationDictionaryFailure.NotFound -> "dictionary_entry_not_found"
        is VoiceDictationDictionaryFailure.RateLimited -> "dictionary_rate_limited"
        is VoiceDictationDictionaryFailure.Failed -> code
    }
