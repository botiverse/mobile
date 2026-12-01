package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Local learning for the personal dictation dictionary (#wg-live:#47): what the device keeps per
 * (user, server), when a term is offered, and when it is forgotten.
 */
class VoiceDictationDictionaryLearningTest {
    private class MemoryPreferences : SharedPreferenceStore {
        val values = mutableMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private val day = 24L * 60 * 60 * 1000
    private var now = 1_800_000_000_000L
    private val prefs = MemoryPreferences()
    private val store = VoiceDictationDictionaryCandidateStore(prefs, nowMillis = { now })
    private val scopeDb = VoiceDictationDictionaryCandidate(term = "ScopeDB", normalizedTerm = "scopedb")

    @Test
    fun aTermIsOfferedTheSecondTimeItIsLearnedAndOnlyInItsOwnScope() {
        assertNull(store.record("u1", "s1", listOf(scopeDb)))
        assertNull(store.record("u1", "s2", listOf(scopeDb)), "another server counts on its own")
        val offer = assertNotNull(store.record("u1", "s1", listOf(scopeDb)))
        assertEquals("ScopeDB", offer.displayTerm)
        assertEquals(2, offer.count)
        // Only the term and its counters are kept: no sentence, no misheard form.
        val kept = store.snapshot("u1", "s1").single()
        assertEquals(VoiceDictationDictionaryCandidateRecord("scopedb", "ScopeDB", 2, now, now, 0L), kept)
    }

    @Test
    fun dontAskAgainRestsNinetyDaysAndAnUnansweredOfferSeven() {
        store.record("u1", "s1", listOf(scopeDb))
        store.record("u1", "s1", listOf(scopeDb))
        store.suppress("u1", "s1", "scopedb", VOICE_DICTATION_CANDIDATE_DISMISS_MS)
        now += 89 * day
        assertNull(store.record("u1", "s1", listOf(scopeDb)), "still within 90 days, though not seen for 14")
        now += 2 * day
        assertNotNull(store.record("u1", "s1", listOf(scopeDb)))

        store.suppress("u1", "s1", "scopedb", VOICE_DICTATION_CANDIDATE_TIMEOUT_COOLDOWN_MS)
        now += 6 * day
        assertNull(store.record("u1", "s1", listOf(scopeDb)))
        now += 2 * day
        assertNotNull(store.record("u1", "s1", listOf(scopeDb)))
    }

    @Test
    fun countsExpireFourteenDaysAfterTheLastSightingAndTheScopeKeepsAHundred() {
        store.record("u1", "s1", listOf(scopeDb))
        now += 15 * day
        assertNull(store.record("u1", "s1", listOf(scopeDb)), "the first sighting expired: this is a new first")

        repeat(VOICE_DICTATION_CANDIDATES_MAX_PER_SCOPE + 5) { index ->
            now += 1
            store.record("u1", "s1", listOf(VoiceDictationDictionaryCandidate("Term$index", "term$index")))
        }
        val kept = store.snapshot("u1", "s1")
        assertEquals(VOICE_DICTATION_CANDIDATES_MAX_PER_SCOPE, kept.size)
        assertTrue(kept.none { it.normalizedTerm == "scopedb" || it.normalizedTerm == "term0" }, "least recently seen go first")
    }

    @Test
    fun turningAutoLearnOffOrClearingForgetsTheUsersTermsAndSignOutForgetsAll() {
        store.record("u1", "s1", listOf(scopeDb))
        store.record("u1", "s2", listOf(scopeDb))
        store.record("u2", "s1", listOf(scopeDb))
        store.clearUser("u1")
        assertTrue(store.snapshot("u1", "s1").isEmpty() && store.snapshot("u1", "s2").isEmpty())
        assertEquals(1, store.snapshot("u2", "s1").size)
        store.clearAll()
        assertTrue(prefs.values.isEmpty())
    }

    @Test
    fun readsTheServersDictionaryPayloadAndKeepsAnUnknownSource() {
        // Shape of botiverse/slock d89185873f voiceDictationDictionaryService.getVoiceDictationDictionary.
        val body =
            """{"settings":{"enabled":true,"autoLearnEnabled":false},"entries":[""" +
                """{"id":"0b6f1c2e-5d4a-4c3b-9a8e-7f6d5c4b3a21","term":"ScopeDB","source":"learned","createdAt":"2026-12-01T10:00:00.000Z","updatedAt":"2026-12-01T10:00:00.000Z"},""" +
                """{"id":"cf5d7bb5-6bbe-4304-bc87-1ab40601a98e","term":"holt-live","source":"imported","createdAt":"2026-12-01T09:00:00.000Z","updatedAt":"2026-12-01T09:00:00.000Z"},""" +
                """{"id":7}],""" +
                """"limits":{"maxEntries":200,"maxTermCodePoints":60,"hotwordMaxCodePoints":20,"maxInjectedHot":40,"maxInjectedTerms":80}}"""
        val snapshot = assertNotNull(parseVoiceDictationDictionarySnapshot(body))
        assertEquals(VoiceDictationDictionarySettings(enabled = true, autoLearnEnabled = false), snapshot.settings)
        assertEquals(listOf("ScopeDB" to "learned", "holt-live" to "imported"), snapshot.entries.map { it.term to it.source })
        assertEquals(60, snapshot.limits.maxTermCodePoints)
    }

    @Test
    fun mapsTheServersRefusalsToWhatTheUserIsTold() {
        fun failure(code: Int, body: String) = parseVoiceDictationDictionaryFailure(HomeNetworkResponse(code = code, bodyText = body))
        assertEquals(
            VoiceDictationDictionaryFailure.InvalidTerm(VoiceDictationDictionaryInvalidReason.TooManyWords, null),
            failure(400, """{"error":"Dictionary term can contain at most 6 words.","code":"invalid_term","details":{"reason":"too_many_words"}}"""),
        )
        assertEquals(
            VoiceDictationDictionaryFailure.LimitReached(200, null),
            failure(409, """{"error":"limit","code":"dictionary_limit_reached","details":{"maxEntries":200}}"""),
        )
        assertEquals(
            VoiceDictationDictionaryFailure.Disabled(null),
            failure(404, """{"error":"Personal voice dictation dictionary is not enabled.","code":"voice_dictation_dictionary_disabled"}"""),
        )
    }

    @Test
    fun manualValidationCountsCodePointsAgainstTheServersLimit() {
        val astral = "𠮷".repeat(5) // 5 code points, 10 UTF-16 units
        assertTrue(validateVoiceDictationDictionaryTerm(astral, maxTermCodePoints = 5) is VoiceDictationDictionaryTermValidation.Valid)
        assertEquals(
            VoiceDictationDictionaryTermValidation.Invalid(VoiceDictationDictionaryInvalidReason.TooLong),
            validateVoiceDictationDictionaryTerm(astral, maxTermCodePoints = 4),
        )
    }
}
