package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
    /**
     * Whether a composer now on [other] is the one this target was recorded in: the same server
     * and channel, and the same thread, or a thread the composer created by that send.
     */
    fun sameComposerAs(other: VoiceDictationDictionaryTarget?): Boolean =
        other != null && other.serverId == serverId && other.channelId == channelId && (threadId == null || threadId == other.threadId)

    companion object {
        /** Null without a server. */
        fun of(serverId: String?, channelId: String?, threadId: String?): VoiceDictationDictionaryTarget? {
            val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return VoiceDictationDictionaryTarget(server, channelId?.trim()?.takeIf { it.isNotEmpty() }, threadId?.trim()?.takeIf { it.isNotEmpty() })
        }
    }
}

/** An offer fades after this long unanswered (8–10 s), counted from when it was made. */
@RaftCoreInternalApi const val VOICE_DICTATION_DICTIONARY_PROMPT_TTL_MS: Long = 9_000L

/**
 * The add-to-dictionary offer shown in the post-dictation slot of the one composer ([ownerKey], on
 * [target]) whose send produced it.
 */
@RaftCoreInternalApi
data class VoiceDictationDictionaryPrompt(
    val userId: String,
    val target: VoiceDictationDictionaryTarget,
    /** The composer instance that sent; no other composer shows the offer. */
    val ownerKey: String,
    val normalizedTerm: String,
    val displayTerm: String,
    /** Distinguishes two offers of the same term. */
    val id: Long,
) {
    val serverId: String get() = target.serverId
}

/**
 * The account's personal dictation dictionary and its local learning (#wg-live:#47). Settings
 * reads and edits it; the composer hands it one (dictation-end snapshot, sent text) pair per send.
 * Neither text leaves the device: only a term the user confirms is posted.
 */
@RaftCoreInternalApi
class SharedVoiceDictationDictionaryStore(
    private val api: VoiceDictationDictionaryApi,
    private val candidates: VoiceDictationDictionaryCandidateStore,
    private val featureFlags: SharedServerFeatureFlags,
    private val currentUserId: suspend () -> String?,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {},
    /** Learning runs only while `RAFT_PRIVACY_MODE` is explicitly off (web `privacyMode === "off"`). */
    private val privacyAllowsLearning: () -> Boolean = { RaftTelemetryPrivacy.state.value == RaftPrivacyMode.Off },
    /** The dictionary flag for one server (the evaluated per-server flags). */
    private val flagLookup: (ServerId) -> Boolean = { featureFlags.isEnabled(it, VOICE_DICTATION_DICTIONARY_FEATURE_FLAG_KEY) },
) {
    private val mutableState = MutableStateFlow(VoiceDictationDictionaryState())
    val state: StateFlow<VoiceDictationDictionaryState> = mutableState.asStateFlow()

    private val mutablePrompt = MutableStateFlow<VoiceDictationDictionaryPrompt?>(null)
    val prompt: StateFlow<VoiceDictationDictionaryPrompt?> = mutablePrompt.asStateFlow()

    private val loadMutex = Mutex()
    private var loadJob: Job? = null
    private var promptSequence = 0L
    private var promptExpiry: Job? = null
    /** The current offer once a composer showed it: only a shown offer rests 7 days when it fades. */
    private var shownPromptId: Long? = null
    /** The offer whose 加入 is in flight: it neither fades nor is replaced meanwhile. */
    private var acceptingPromptId: Long? = null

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
                    if (!result.value.settings.autoLearnEnabled) {
                        candidates.clearUser(userId)
                        dismissPrompt()
                    }
                }
                is VoiceDictationDictionaryResult.Err -> {
                    logger("voice_dictionary_load_failed code=${result.failure.diagnosticCode()}")
                    mutableState.update { it.copy(loading = false, loadFailure = result.failure) }
                }
            }
        }
    }

    /** Adds [term] (validated by the caller with the loaded limits). */
    suspend fun add(term: String, source: String, flagServerId: String?): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> {
        mutableState.update { it.copy(adding = true) }
        val result = api.upsert(term = term, source = source, flagServerId = flagServerId?.let(::ServerId))
        mutableState.update { state ->
            val next = state.copy(adding = false)
            if (result is VoiceDictationDictionaryResult.Ok) next.withEntry(result.value.entry) else next
        }
        if (result is VoiceDictationDictionaryResult.Ok) {
            currentUserId()?.let { userId -> candidates.remove(userId, serverId = null, normalizedTerm = normalizeVoiceDictationDictionaryKey(result.value.entry.term)) }
        } else if (result is VoiceDictationDictionaryResult.Err) {
            logger("voice_dictionary_add_failed source=$source code=${result.failure.diagnosticCode()}")
        }
        return result
    }

    suspend fun delete(entryId: String): VoiceDictationDictionaryResult<Unit> {
        mutableState.update { it.copy(deletingIds = it.deletingIds + entryId) }
        val result = api.delete(entryId)
        val gone = result is VoiceDictationDictionaryResult.Ok ||
            (result as? VoiceDictationDictionaryResult.Err)?.failure is VoiceDictationDictionaryFailure.NotFound
        mutableState.update { state ->
            val next = state.copy(deletingIds = state.deletingIds - entryId)
            if (gone) next.withoutEntry(entryId) else next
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
            currentUserId()?.let(candidates::clearUser)
            dismissPrompt()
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
        if (result is VoiceDictationDictionaryResult.Ok && !result.value.autoLearnEnabled) {
            currentUserId()?.let(candidates::clearUser)
            dismissPrompt()
        } else if (result is VoiceDictationDictionaryResult.Err) {
            logger("voice_dictionary_settings_failed code=${result.failure.diagnosticCode()}")
        }
        return result
    }

    /**
     * One actual send after a dictation in composer [ownerKey] on [target]: diffs
     * [dictatedSnapshot] (the composer right after dictation ended) against [sentText] once and
     * counts the extracted terms locally. Runs only with the flag on, auto-learn on and privacy
     * mode off (web `useComposerVoiceDictation.reportSubmitted`, slock #17802). A new offer
     * replaces an unanswered one, shown or not.
     */
    fun learnFromSend(target: VoiceDictationDictionaryTarget, ownerKey: String, dictatedSnapshot: String, sentText: String) {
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
            val offer = candidates.record(userId, serverId, extracted) ?: return@launch
            logger("voice_dictionary_offer extracted=${extracted.size} count=${offer.count}")
            val current = mutablePrompt.value
            if (current != null && current.id == acceptingPromptId) return@launch
            val next =
                VoiceDictationDictionaryPrompt(
                    userId = userId,
                    target = target,
                    ownerKey = ownerKey,
                    normalizedTerm = offer.normalizedTerm,
                    displayTerm = offer.displayTerm,
                    id = ++promptSequence,
                )
            setPrompt(next)
            promptExpiry = scope.launch {
                delay(VOICE_DICTATION_DICTIONARY_PROMPT_TTL_MS)
                expirePrompt(next)
            }
        }
    }

    /** A composer is showing [prompt]: fading unanswered from now on starts the 7-day rest. */
    fun markPromptShown(prompt: VoiceDictationDictionaryPrompt) {
        if (mutablePrompt.value?.id == prompt.id) shownPromptId = prompt.id
    }

    /**
     * Composer [ownerKey] switched conversations, went away or started a new dictation: its offer
     * goes unanswered, without a rest (null: whichever composer holds it).
     */
    fun dropPrompt(ownerKey: String? = null) {
        val current = mutablePrompt.value ?: return
        if (current.id == acceptingPromptId) return
        if (ownerKey == null || current.ownerKey == ownerKey) closePrompt(current)
    }

    /** The offer's time ran out: a shown one rests 7 days, one never shown is just dropped. */
    private fun expirePrompt(prompt: VoiceDictationDictionaryPrompt) {
        if (mutablePrompt.value?.id != prompt.id || prompt.id == acceptingPromptId) return
        if (prompt.id == shownPromptId) promptTimedOut(prompt) else closePrompt(prompt)
    }

    private fun setPrompt(prompt: VoiceDictationDictionaryPrompt?) {
        promptExpiry?.cancel()
        promptExpiry = null
        shownPromptId = null
        mutablePrompt.value = prompt
    }

    /**
     * 加入: posts the term as `learned`. The request runs in the store's scope, so leaving the
     * conversation does not cancel it; the offer stays open until [finishPrompt] so its result
     * can show.
     */
    suspend fun acceptPrompt(prompt: VoiceDictationDictionaryPrompt): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> =
        scope.async {
            acceptingPromptId = prompt.id
            try {
                val result = add(term = prompt.displayTerm, source = VOICE_DICTATION_DICTIONARY_SOURCE_LEARNED, flagServerId = prompt.serverId)
                if (result is VoiceDictationDictionaryResult.Ok) candidates.remove(prompt.userId, prompt.serverId, prompt.normalizedTerm)
                result
            } finally {
                if (acceptingPromptId == prompt.id) acceptingPromptId = null
            }
        }.await()

    /** Closes the offer after its result was shown. */
    fun finishPrompt(prompt: VoiceDictationDictionaryPrompt) {
        closePrompt(prompt)
    }

    /** 不再提示: not offered again for 90 days. */
    fun dismissPromptForever(prompt: VoiceDictationDictionaryPrompt) {
        closePrompt(prompt)
        candidates.suppress(prompt.userId, prompt.serverId, prompt.normalizedTerm, VOICE_DICTATION_CANDIDATE_DISMISS_MS)
    }

    /** The offer faded unanswered: not offered again for 7 days. */
    fun promptTimedOut(prompt: VoiceDictationDictionaryPrompt) {
        closePrompt(prompt)
        candidates.suppress(prompt.userId, prompt.serverId, prompt.normalizedTerm, VOICE_DICTATION_CANDIDATE_TIMEOUT_COOLDOWN_MS)
    }

    private fun closePrompt(prompt: VoiceDictationDictionaryPrompt) {
        if (mutablePrompt.value?.id == prompt.id) setPrompt(null)
    }

    private fun dismissPrompt() {
        acceptingPromptId = null
        setPrompt(null)
    }

    /**
     * A session was established: every other person's learned candidates go, whether or not this
     * store loaded anything yet; when it held another person, their dictionary and offer go too.
     */
    fun onAuthenticated(userId: String?) {
        val next = userId?.trim()?.takeIf { it.isNotEmpty() }
        candidates.retainOnlyUser(next)
        val previous = mutableState.value.userId
        if (mutablePrompt.value?.userId?.let { it != next } == true) dismissPrompt()
        if (previous == null || previous == next) return
        loadJob?.cancel()
        mutableState.value = VoiceDictationDictionaryState()
        dismissPrompt()
    }

    /** Sign-out: nothing of the previous account stays in memory or on the device. */
    fun onSignedOut() {
        loadJob?.cancel()
        mutableState.value = VoiceDictationDictionaryState()
        dismissPrompt()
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
        is VoiceDictationDictionaryFailure.Disabled -> "voice_dictation_dictionary_disabled"
        is VoiceDictationDictionaryFailure.NotFound -> "dictionary_entry_not_found"
        is VoiceDictationDictionaryFailure.RateLimited -> "dictionary_rate_limited"
        is VoiceDictationDictionaryFailure.Failed -> code
    }
