package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * When the composer learns a dictionary term and what that sends (#wg-live:#47, web slock #17802,
 * artin 12-02): flag on, auto-learn on and privacy mode off, or nothing is counted; a term
 * corrected twice is added silently, and any refusal is dropped silently.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SharedVoiceDictationDictionaryStoreTest {
    private class MemoryPreferences : SharedPreferenceStore {
        val values = mutableMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class FlagsApi(private val on: Boolean) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[{"key":"$VOICE_DICTATION_DICTIONARY_FEATURE_FLAG_KEY","enabled":$on}]}""")
    }

    private class FakeDictionaryApi(
        var autoLearn: Boolean,
        var entries: List<VoiceDictationDictionaryEntry> = emptyList(),
        var upsertFailure: VoiceDictationDictionaryFailure? = null,
    ) : VoiceDictationDictionaryApi {
        val upserts = mutableListOf<Triple<String, String, ServerId?>>()
        var loads = 0
        var onLoad: () -> Unit = {}

        override suspend fun load(priority: DataRequestPriority): VoiceDictationDictionaryResult<VoiceDictationDictionarySnapshot> {
            loads++
            onLoad()
            return VoiceDictationDictionaryResult.Ok(
                VoiceDictationDictionarySnapshot(
                    settings = VoiceDictationDictionarySettings(enabled = true, autoLearnEnabled = autoLearn),
                    entries = entries,
                    limits = VoiceDictationDictionaryLimits(),
                ),
            )
        }

        override suspend fun upsert(term: String, source: String, flagServerId: ServerId?): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> {
            upserts += Triple(term, source, flagServerId)
            upsertFailure?.let { return VoiceDictationDictionaryResult.Err(it) }
            return VoiceDictationDictionaryResult.Ok(
                VoiceDictationDictionaryUpsert(VoiceDictationDictionaryEntry("e-$term", term, source, "2026-12-01T00:00:00.000Z", "2026-12-01T00:00:00.000Z"), created = true),
            )
        }

        override suspend fun delete(entryId: String) = VoiceDictationDictionaryResult.Ok(Unit)

        override suspend fun clear() = VoiceDictationDictionaryResult.Ok(Unit)

        override suspend fun patchSettings(enabled: Boolean?, autoLearnEnabled: Boolean?, flagServerId: ServerId?) =
            VoiceDictationDictionaryResult.Ok(VoiceDictationDictionarySettings(autoLearnEnabled = autoLearnEnabled ?: true))
    }

    private val dictated = "Please review the scope db schema changes before we ship to staging tonight."
    private val sent = "Please review the ScopeDB schema changes before we ship to staging tonight."
    private val channelA = VoiceDictationDictionaryTarget("s1", "ch-a", null)
    private val learned: Triple<String, String, ServerId?> = Triple("ScopeDB", VOICE_DICTATION_DICTIONARY_SOURCE_LEARNED, ServerId("s1"))

    private fun TestScope.store(
        flagOn: Boolean = true,
        autoLearn: Boolean = true,
        privacyOff: Boolean = true,
        api: FakeDictionaryApi = FakeDictionaryApi(autoLearn),
        prefs: MemoryPreferences = MemoryPreferences(),
        userId: () -> String? = { "u1" },
        logger: (String) -> Unit = {},
    ): SharedVoiceDictationDictionaryStore =
        SharedVoiceDictationDictionaryStore(
            api = api,
            candidates = VoiceDictationDictionaryCandidateStore(prefs),
            featureFlags = SharedServerFeatureFlags(FlagsApi(flagOn)),
            currentUserId = userId,
            // Not backgroundScope: TestScope.advanceUntilIdle does not wait for background work.
            scope = this,
            logger = logger,
            noticeSeen = VoiceDictationDictionaryNoticeSeenStore(prefs),
            privacyAllowsLearning = { privacyOff },
            flagLookup = { it == ServerId("s1") && flagOn },
        )

    private fun TestScope.send(store: SharedVoiceDictationDictionaryStore, from: String = dictated, to: String = sent) {
        store.learnFromSend(channelA, from, to)
        advanceUntilIdle()
    }

    @Test
    fun theSecondCorrectionAddsTheTermSilentlyAsLearnedForThatServer() = runTest {
        val api = FakeDictionaryApi(autoLearn = true)
        val prefs = MemoryPreferences()
        val store = store(api = api, prefs = prefs)
        send(store)
        assertTrue(api.upserts.isEmpty(), "one correction is not enough")
        send(store)
        assertEquals<List<Triple<String, String, ServerId?>>>(listOf(learned), api.upserts)
        assertEquals(listOf("ScopeDB"), store.state.value.snapshot?.entries?.map { it.term })
        assertTrue(VoiceDictationDictionaryCandidateStore(prefs).snapshot("u1", "s1").isEmpty(), "its local count goes")
        assertTrue(!store.state.value.adding, "a silent add does not show as the Settings add in flight")
    }

    @Test
    fun nothingIsLearnedWithTheFlagOffAutoLearnOffOrPrivacyModeOn() = runTest {
        for (setup in listOf(Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            val api = FakeDictionaryApi(autoLearn = setup.second)
            val store = store(flagOn = setup.first, privacyOff = setup.third, api = api)
            send(store)
            send(store)
            assertTrue(api.upserts.isEmpty())
        }
    }

    @Test
    fun aRefusedLearnedAddIsDroppedSilentlyAndNotRetried() = runTest {
        val failures =
            listOf(
                VoiceDictationDictionaryFailure.LimitReached(200, null),
                VoiceDictationDictionaryFailure.InvalidTerm(VoiceDictationDictionaryInvalidReason.NotUseful, null),
                VoiceDictationDictionaryFailure.Failed("network", null, null),
            )
        for (failure in failures) {
            val api = FakeDictionaryApi(autoLearn = true, upsertFailure = failure)
            val prefs = MemoryPreferences()
            val store = store(api = api, prefs = prefs)
            send(store)
            send(store)
            assertEquals(1, api.upserts.size, "$failure: one attempt")
            assertTrue(VoiceDictationDictionaryCandidateStore(prefs).snapshot("u1", "s1").isEmpty(), "$failure: dropped locally")
            send(store)
            assertEquals(1, api.upserts.size, "$failure: not retried; counting starts over")
            assertTrue(store.state.value.loadFailure == null)
        }
    }

    @Test
    fun autoLearnDisabledFromTheServerPurgesCandidatesAndSyncsTheToggleOff() = runTest {
        val api = FakeDictionaryApi(autoLearn = true, upsertFailure = VoiceDictationDictionaryFailure.AutoLearnDisabled(null))
        val prefs = MemoryPreferences()
        val candidates = VoiceDictationDictionaryCandidateStore(prefs)
        candidates.record("u1", "s2", listOf(VoiceDictationDictionaryCandidate("Soniox", "soniox")))
        val store = store(api = api, prefs = prefs)
        send(store)
        send(store)
        assertEquals(1, api.upserts.size)
        assertEquals(false, store.state.value.snapshot?.settings?.autoLearnEnabled)
        assertTrue(candidates.snapshot("u1", "s2").isEmpty(), "every scope of the account goes")
        send(store)
        send(store)
        assertEquals(1, api.upserts.size, "nothing more is learned")
    }

    @Test
    fun aTermDeletedInSettingsIsNotLearnedBack() = runTest {
        val api = FakeDictionaryApi(autoLearn = true, entries = listOf(VoiceDictationDictionaryEntry("e1", "ScopeDB", "learned", "", "")))
        val prefs = MemoryPreferences()
        val store = store(api = api, prefs = prefs)
        store.load(force = true)
        advanceUntilIdle()
        assertTrue(store.delete("e1") is VoiceDictationDictionaryResult.Ok)
        api.entries = emptyList()
        assertTrue(VoiceDictationDictionaryCandidateStore(prefs).isDeletedRecently("u1", "scopedb"))
        send(store)
        send(store)
        send(store)
        assertTrue(api.upserts.isEmpty())
    }

    @Test
    fun theLearningNoticeShowsOnTheFirstPressUntilAnsweredAndThenNeverAgain() = runTest {
        val prefs = MemoryPreferences()
        val store = store(prefs = prefs)
        store.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        val notice = assertNotNull(store.notice.value)
        assertEquals("u1", notice.userId)
        // Not answered (covered, or the app went away): it is not seen yet.
        val restarted = store(prefs = prefs)
        restarted.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNotNull(restarted.notice.value)

        store.answerNotice(notice)
        assertNull(store.notice.value)
        val again = store(prefs = prefs)
        again.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNull(again.notice.value, "answered once: never again for this account")
        val other = store(prefs = prefs, userId = { "u2" })
        other.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNotNull(other.notice.value, "per account")
    }

    @Test
    fun theLearningNoticeNeedsTheFlagAndLearningOn() = runTest {
        for (store in listOf(store(flagOn = false), store(autoLearn = false), store(privacyOff = false))) {
            store.onVoiceButtonPressed("s1")
            advanceUntilIdle()
            assertNull(store.notice.value)
        }
        val store = store()
        store.onVoiceButtonPressed("s9")
        advanceUntilIdle()
        assertNull(store.notice.value, "the flag is off on that server")
    }

    @Test
    fun aSessionForSomeoneElsePurgesOtherAccountsCandidatesEvenBeforeAnyLoad() = runTest {
        val prefs = MemoryPreferences()
        val candidates = VoiceDictationDictionaryCandidateStore(prefs)
        val term = listOf(VoiceDictationDictionaryCandidate(term = "ScopeDB", normalizedTerm = "scopedb"))
        candidates.record("u0", "s1", term)
        candidates.record("u1", "s1", term)
        val store = store(prefs = prefs, userId = { "u1" })
        assertNull(store.state.value.userId, "nothing loaded in this process")
        store.onAuthenticated("u1")
        assertTrue(candidates.snapshot("u0", "s1").isEmpty())
        assertEquals(1, candidates.snapshot("u1", "s1").size)
    }

    @Test
    fun theEagerAuthListenerPurgesAtStartOnNewSessionsAndOnSignOut() = runTest {
        val prefs = MemoryPreferences()
        val candidates = VoiceDictationDictionaryCandidateStore(prefs)
        val term = listOf(VoiceDictationDictionaryCandidate(term = "ScopeDB", normalizedTerm = "scopedb"))
        candidates.record("u0", "s1", term)
        candidates.record("u1", "s1", term)
        var current: String? = "u1"
        val events = MutableSharedFlow<AuthSessionEvent>()
        val job = purgeVoiceDictationCandidatesOnAuth(prefs, events) { current }
        runCurrent()
        assertTrue(candidates.snapshot("u0", "s1").isEmpty(), "at start: only the signed-in account's candidates stay")
        assertEquals(1, candidates.snapshot("u1", "s1").size)

        candidates.record("u2", "s1", term)
        current = "u2"
        events.emit(AuthSessionEvent.Authenticated(generation = 1))
        runCurrent()
        assertTrue(candidates.snapshot("u1", "s1").isEmpty())
        assertEquals(1, candidates.snapshot("u2", "s1").size)

        events.emit(AuthSessionEvent.Cleared(generation = 2, reason = AuthSessionClearReason.Logout))
        runCurrent()
        assertTrue(prefs.values.isEmpty())
        job.cancel()
    }

    @Test
    fun aLearnStillLoadingWhenTheUserSwitchesRecordsNothingForTheOldUser() = runTest {
        val prefs = MemoryPreferences()
        val api = FakeDictionaryApi(autoLearn = true)
        var current = "u1"
        val store = store(api = api, prefs = prefs, userId = { current })
        // The learn's load is in flight when someone else signs in and the purge runs.
        api.onLoad = {
            current = "u2"
            VoiceDictationDictionaryCandidateStore(prefs).retainOnlyUser("u2")
        }
        send(store)
        assertTrue(VoiceDictationDictionaryCandidateStore(prefs).snapshot("u1", "s1").isEmpty(), "nothing written back after the purge")
        assertTrue(api.upserts.isEmpty())
    }

    @Test
    fun autoLearnFoundOffOnLoadPurgesThisDevicesCandidates() = runTest {
        val prefs = MemoryPreferences()
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api, prefs = prefs)
        send(store)
        assertTrue(prefs.values.isNotEmpty())
        // Turned off on the web or another device.
        api.autoLearn = false
        store.load(force = true)
        advanceUntilIdle()
        assertTrue(prefs.values.isEmpty())
    }

    @Test
    fun noticeMarkedSeenWhileInitialLoadIsInFlightDoesNotReappear() = runTest {
        val prefs = MemoryPreferences()
        val logs = mutableListOf<String>()
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api, prefs = prefs, logger = { logs += it })
        api.onLoad = {
            // Simulates the user answering the notice or visiting Settings while loadNow is in flight.
            store.markNoticeSeenFromSettings("u1")
        }
        store.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNull(store.notice.value)
        assertTrue(logs.any { it.contains("voice_dictionary_notice_already_seen stage=post_load") })
    }

    @Test
    fun openingVoiceDictationSettingsMarksNoticeSeenAndClearsActiveNotice() = runTest {
        val prefs = MemoryPreferences()
        val logs = mutableListOf<String>()
        val store = store(prefs = prefs, logger = { logs += it })
        store.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNotNull(store.notice.value)
        assertTrue(logs.any { it == "voice_dictionary_notice_shown" })

        store.markNoticeSeenFromSettings("u1")
        assertNull(store.notice.value)
        assertTrue(logs.any { it == "voice_dictionary_notice_answered source=settings_page persisted=true" })

        val restarted = store(prefs = prefs, logger = { logs += it })
        restarted.onVoiceButtonPressed("s1")
        advanceUntilIdle()
        assertNull(restarted.notice.value)
        assertTrue(logs.any { it == "voice_dictionary_notice_already_seen stage=pre_load" })
    }
}
