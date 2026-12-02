package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Local learning for the personal dictation dictionary (#wg-live:#47): what the device keeps per
 * (user, server), when a term is ready to be added, and when it is forgotten.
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
    fun aTermIsReadyTheSecondTimeItIsLearnedAndOnlyInItsOwnScope() {
        assertTrue(store.record("u1", "s1", listOf(scopeDb)).isEmpty())
        assertTrue(store.record("u1", "s2", listOf(scopeDb)).isEmpty(), "another server counts on its own")
        val offer = store.record("u1", "s1", listOf(scopeDb)).single()
        assertEquals("ScopeDB", offer.displayTerm)
        assertEquals(2, offer.count)
        // Only the term and its counters are kept: no sentence, no misheard form.
        val kept = store.snapshot("u1", "s1").single()
        assertEquals(VoiceDictationDictionaryCandidateRecord("scopedb", "ScopeDB", 2, now, now, 0L), kept)
    }

    @Test
    fun aTermDeletedInSettingsIsNotLearnedOnAnyServerForNinetyDays() {
        store.record("u1", "s1", listOf(scopeDb))
        store.record("u1", "s2", listOf(scopeDb))
        store.suppressDeleted("u1", "scopedb", "ScopeDB")
        assertTrue(store.snapshot("u1", "s1").isEmpty() && store.snapshot("u1", "s2").isEmpty(), "its counts go everywhere")
        assertTrue(store.isDeletedRecently("u1", "scopedb"))
        now += 89 * day
        store.record("u1", "s3", listOf(scopeDb))
        assertTrue(store.record("u1", "s3", listOf(scopeDb)).isEmpty(), "still within 90 days, on any server")
        assertTrue(store.snapshot("u1", "s3").isEmpty(), "not even counted")
        assertTrue(!store.isDeletedRecently("u2", "scopedb"), "per account")
        now += 2 * day
        store.record("u1", "s3", listOf(scopeDb))
        assertEquals("ScopeDB", store.record("u1", "s3", listOf(scopeDb)).single().displayTerm)
    }

    @Test
    fun aFailedLearnedAddDropsTheTermButKeepsTheDeletionCooldown() {
        store.suppressDeleted("u1", "holt-live", "holt-live")
        store.record("u1", "s1", listOf(scopeDb))
        store.record("u1", "s1", listOf(scopeDb))
        store.remove("u1", serverId = null, normalizedTerm = "scopedb")
        store.remove("u1", serverId = null, normalizedTerm = "holt-live")
        assertTrue(store.snapshot("u1", "s1").isEmpty())
        assertTrue(store.isDeletedRecently("u1", "holt-live"))
        assertTrue(store.record("u1", "s1", listOf(scopeDb)).isEmpty(), "dropped, not retried: counting starts over")
    }

    @Test
    fun clearingTheUserAlsoEndsTheirDeletionCooldowns() {
        store.suppressDeleted("u1", "scopedb", "ScopeDB")
        store.clearUser("u1")
        assertTrue(!store.isDeletedRecently("u1", "scopedb"))
    }

    @Test
    fun theLearningNoticeIsSeenPerAccountAndSurvivesSignOutsCandidatePurge() {
        val seen = VoiceDictationDictionaryNoticeSeenStore(prefs)
        assertTrue(!seen.isSeen("u1"))
        seen.markSeen("u1")
        assertTrue(seen.isSeen("u1"))
        assertTrue(!seen.isSeen("u2"))
        store.clearAll()
        assertTrue(seen.isSeen("u1"))
    }

    @Test
    fun countsExpireFourteenDaysAfterTheLastSightingAndTheScopeKeepsAHundred() {
        store.record("u1", "s1", listOf(scopeDb))
        now += 15 * day
        assertTrue(store.record("u1", "s1", listOf(scopeDb)).isEmpty(), "the first sighting expired: this is a new first")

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
            VoiceDictationDictionaryFailure.AutoLearnDisabled(null),
            failure(409, """{"error":"Auto-learn is off.","code":"auto_learn_disabled"}"""),
        )
        assertEquals(
            VoiceDictationDictionaryFailure.Disabled(null),
            failure(404, """{"error":"Personal voice dictation dictionary is not enabled.","code":"voice_dictation_dictionary_disabled"}"""),
        )
    }

    @Test
    fun autoLearnIsOnUnlessTheServerSaysOff() {
        val limits = """"limits":{"maxEntries":200,"maxTermCodePoints":60,"hotwordMaxCodePoints":20,"maxInjectedHot":40,"maxInjectedTerms":80}"""
        assertEquals(true, parseVoiceDictationDictionarySnapshot("""{"settings":{"enabled":true},"entries":[],$limits}""")?.settings?.autoLearnEnabled)
        assertEquals(false, parseVoiceDictationDictionarySnapshot("""{"settings":{"enabled":true,"autoLearnEnabled":false},"entries":[],$limits}""")?.settings?.autoLearnEnabled)
        assertEquals(true, VoiceDictationDictionarySettings().autoLearnEnabled)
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
