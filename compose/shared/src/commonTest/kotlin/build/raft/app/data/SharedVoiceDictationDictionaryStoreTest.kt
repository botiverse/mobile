package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertNotEquals
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * When the composer may learn a dictionary term and what confirming it sends (#wg-live:#47, web
 * slock #17802): flag on, auto-learn on and privacy mode off, or nothing is counted.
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

    private class FakeDictionaryApi(var autoLearn: Boolean, var entries: List<VoiceDictationDictionaryEntry> = emptyList()) : VoiceDictationDictionaryApi {
        val upserts = mutableListOf<Triple<String, String, ServerId?>>()

        override suspend fun load(priority: DataRequestPriority) =
            VoiceDictationDictionaryResult.Ok(
                VoiceDictationDictionarySnapshot(
                    settings = VoiceDictationDictionarySettings(enabled = true, autoLearnEnabled = autoLearn),
                    entries = entries,
                    limits = VoiceDictationDictionaryLimits(),
                ),
            )

        override suspend fun upsert(term: String, source: String, flagServerId: ServerId?): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> {
            upserts += Triple(term, source, flagServerId)
            return VoiceDictationDictionaryResult.Ok(
                VoiceDictationDictionaryUpsert(VoiceDictationDictionaryEntry("e1", term, source, "2026-12-01T00:00:00.000Z", "2026-12-01T00:00:00.000Z"), created = true),
            )
        }

        override suspend fun delete(entryId: String) = VoiceDictationDictionaryResult.Ok(Unit)

        override suspend fun clear() = VoiceDictationDictionaryResult.Ok(Unit)

        override suspend fun patchSettings(enabled: Boolean?, autoLearnEnabled: Boolean?, flagServerId: ServerId?) =
            VoiceDictationDictionaryResult.Ok(VoiceDictationDictionarySettings(autoLearnEnabled = autoLearnEnabled ?: false))
    }

    private val dictated = "Please review the scope db schema changes before we ship to staging tonight."
    private val sent = "Please review the ScopeDB schema changes before we ship to staging tonight."
    private val dictated2 = "Make sure the postgresql migration script passes on staging before cutting release."
    private val sent2 = "Make sure the PostgreSQL migration script passes on staging before cutting release."

    private val channelA = VoiceDictationDictionaryTarget("s1", "ch-a", null)
    private val channelB = VoiceDictationDictionaryTarget("s1", "ch-b", null)

    private fun TestScope.store(
        flagOn: Boolean = true,
        autoLearn: Boolean = true,
        privacyOff: Boolean = true,
        api: FakeDictionaryApi = FakeDictionaryApi(autoLearn),
        prefs: MemoryPreferences = MemoryPreferences(),
        userId: () -> String? = { "u1" },
    ): SharedVoiceDictationDictionaryStore {
        return SharedVoiceDictationDictionaryStore(
            api = api,
            candidates = VoiceDictationDictionaryCandidateStore(prefs),
            featureFlags = SharedServerFeatureFlags(FlagsApi(flagOn)),
            currentUserId = userId,
            // Not backgroundScope: TestScope.advanceUntilIdle does not wait for background work.
            scope = this,
            privacyAllowsLearning = { privacyOff },
            flagLookup = { it == ServerId("s1") && flagOn },
        )
    }

    // runCurrent, not advanceUntilIdle: that would also run the offer's fade timer.
    private fun TestScope.send(
        store: SharedVoiceDictationDictionaryStore,
        target: VoiceDictationDictionaryTarget = channelA,
        owner: String = "composer-a",
        from: String = dictated,
        to: String = sent,
    ) {
        store.learnFromSend(target, owner, from, to)
        runCurrent()
    }

    private fun TestScope.sendTwice(
        store: SharedVoiceDictationDictionaryStore,
        target: VoiceDictationDictionaryTarget = channelA,
        owner: String = "composer-a",
        from: String = dictated,
        to: String = sent,
    ) {
        send(store, target, owner, from, to)
        send(store, target, owner, from, to)
    }

    @Test
    fun theSecondCorrectionOffersTheTermAndAddPostsItAsLearnedForThatServer() = runTest {
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api)
        send(store)
        assertNull(store.prompt.value, "one correction is not enough")
        send(store)
        val prompt = assertNotNull(store.prompt.value)
        assertEquals("ScopeDB", prompt.displayTerm)
        assertEquals(channelA, prompt.target)
        assertEquals("composer-a", prompt.ownerKey)

        assertTrue(store.acceptPrompt(prompt) is VoiceDictationDictionaryResult.Ok)
        assertEquals<List<Triple<String, String, ServerId?>>>(listOf(Triple("ScopeDB", VOICE_DICTATION_DICTIONARY_SOURCE_LEARNED, ServerId("s1"))), api.upserts)
    }

    @Test
    fun nothingIsLearnedWithTheFlagOffAutoLearnOffOrPrivacyModeOn() = runTest {
        for (store in listOf(store(flagOn = false), store(autoLearn = false), store(privacyOff = false))) {
            sendTwice(store)
            assertNull(store.prompt.value)
        }
    }

    @Test
    fun anotherPersonSigningInForgetsThePreviousPersonsCandidates() = runTest {
        val prefs = MemoryPreferences()
        val store = store(prefs = prefs)
        sendTwice(store)
        assertNotNull(store.prompt.value)
        store.onAuthenticated("u2")
        assertNull(store.prompt.value)
        assertTrue(prefs.values.isEmpty())
    }

    @Test
    fun aNewOfferReplacesAnUnansweredOneShownOrNot() = runTest {
        val store = store()
        sendTwice(store)
        val first = assertNotNull(store.prompt.value)
        // Composer B (another channel) learns its own term: B's offer replaces A's hidden one.
        sendTwice(store, target = channelB, owner = "composer-b", from = dictated2, to = sent2)
        val second = assertNotNull(store.prompt.value)
        assertNotEquals(first.id, second.id)
        assertEquals("PostgreSQL", second.displayTerm)
        assertEquals("composer-b", second.ownerKey)
        assertEquals(channelB, second.target)
        store.markPromptShown(second)
        sendTwice(store, from = dictated2, to = sent2)
        assertEquals("composer-a", store.prompt.value?.ownerKey, "a shown offer does not block one either")
    }

    @Test
    fun anOfferFadesFromWhenItWasMadeAndOnlyAShownOneRests() = runTest {
        val store = store()
        sendTwice(store)
        val hidden = assertNotNull(store.prompt.value)
        advanceTimeBy(VOICE_DICTATION_DICTIONARY_PROMPT_TTL_MS - 1)
        assertEquals(hidden.id, store.prompt.value?.id)
        advanceTimeBy(2)
        assertNull(store.prompt.value, "never shown, it still fades")
        send(store)
        val shown = assertNotNull(store.prompt.value, "a never-shown offer does not rest: the next correction offers again")
        store.markPromptShown(shown)
        advanceTimeBy(VOICE_DICTATION_DICTIONARY_PROMPT_TTL_MS + 1)
        assertNull(store.prompt.value)
        send(store)
        assertNull(store.prompt.value, "a shown offer that faded rests 7 days")
    }

    @Test
    fun switchingOrLeavingTheComposerOrStartingADictationDropsTheOffer() = runTest {
        val store = store()
        sendTwice(store)
        store.dropPrompt("composer-b")
        assertNotNull(store.prompt.value, "another composer leaving does not touch A's offer")
        store.dropPrompt("composer-a")
        assertNull(store.prompt.value)
        send(store)
        assertNotNull(store.prompt.value, "dropped without a rest")
        store.dropPrompt()
        assertNull(store.prompt.value, "a dictation starting drops whichever offer is open")
    }

    @Test
    fun anAcceptedOfferStaysUntilItsResultWasShown() = runTest {
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api)
        sendTwice(store)
        val prompt = assertNotNull(store.prompt.value)
        assertTrue(store.acceptPrompt(prompt) is VoiceDictationDictionaryResult.Ok)
        assertEquals(prompt.id, store.prompt.value?.id, "the result shows before the offer closes")
        store.finishPrompt(prompt)
        assertNull(store.prompt.value)
    }

    @Test
    fun theTargetIsTheComposerOrAThreadItsSendCreated() {
        val channel = VoiceDictationDictionaryTarget("s1", "ch-a", null)
        assertTrue(channel.sameComposerAs(VoiceDictationDictionaryTarget("s1", "ch-a", null)))
        assertTrue(channel.sameComposerAs(VoiceDictationDictionaryTarget("s1", "ch-a", "t-new")), "the thread its send created")
        assertTrue(!channel.sameComposerAs(VoiceDictationDictionaryTarget("s1", "ch-b", null)))
        assertTrue(!channel.sameComposerAs(VoiceDictationDictionaryTarget("s2", "ch-a", null)))
        val thread = VoiceDictationDictionaryTarget("s1", "ch-a", "t1")
        assertTrue(!thread.sameComposerAs(VoiceDictationDictionaryTarget("s1", "ch-a", "t2")))
        assertTrue(!thread.sameComposerAs(channel))
        assertNull(VoiceDictationDictionaryTarget.of(" ", "ch", null))
        assertEquals(VoiceDictationDictionaryTarget("s1", null, null), VoiceDictationDictionaryTarget.of(" s1 ", "", " "))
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
    fun autoLearnFoundOffOnLoadPurgesThisDevicesCandidates() = runTest {
        val prefs = MemoryPreferences()
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api, prefs = prefs)
        sendTwice(store)
        assertNotNull(store.prompt.value)
        // Turned off on the web or another device.
        api.autoLearn = false
        store.load(force = true)
        runCurrent()
        assertNull(store.prompt.value)
        assertTrue(prefs.values.isEmpty())
    }
}
