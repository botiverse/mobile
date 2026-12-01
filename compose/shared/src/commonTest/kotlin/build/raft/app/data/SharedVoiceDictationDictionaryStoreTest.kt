package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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

    private class FakeDictionaryApi(var autoLearn: Boolean) : VoiceDictationDictionaryApi {
        val upserts = mutableListOf<Triple<String, String, ServerId?>>()

        override suspend fun load(priority: DataRequestPriority) =
            VoiceDictationDictionaryResult.Ok(
                VoiceDictationDictionarySnapshot(
                    settings = VoiceDictationDictionarySettings(enabled = true, autoLearnEnabled = autoLearn),
                    entries = emptyList(),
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

    private suspend fun TestScope.sendTwice(store: SharedVoiceDictationDictionaryStore) {
        store.learnFromSend("s1", dictated, sent)
        advanceUntilIdle()
        store.learnFromSend("s1", dictated, sent)
        advanceUntilIdle()
    }

    @Test
    fun theSecondCorrectionOffersTheTermAndAddPostsItAsLearnedForThatServer() = runTest {
        val api = FakeDictionaryApi(autoLearn = true)
        val store = store(api = api)
        store.learnFromSend("s1", dictated, sent)
        advanceUntilIdle()
        assertNull(store.prompt.value, "one correction is not enough")
        store.learnFromSend("s1", dictated, sent)
        advanceUntilIdle()
        val prompt = assertNotNull(store.prompt.value)
        assertEquals("ScopeDB", prompt.displayTerm)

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
}
