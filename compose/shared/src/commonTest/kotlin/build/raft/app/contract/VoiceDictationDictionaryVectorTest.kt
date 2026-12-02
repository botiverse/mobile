package build.raft.app.contract

import build.raft.app.data.VOICE_DICTATION_DICTIONARY_SLOCK_SHA
import build.raft.app.data.VoiceDictationDictionaryInvalidReason
import build.raft.app.data.VoiceDictationDictionaryTermValidation
import build.raft.app.data.extractVoiceDictationDictionaryCandidates
import build.raft.app.data.validateVoiceDictationDictionaryTerm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Replays botiverse/slock's cross-platform personal dictionary vectors
 * (`packages/shared/src/testVectors/voiceDictationDictionaryDiff.vectors.json`, #17788: 20 term
 * validation + 32 edit-diff extraction cases) against the app's port
 * ([validateVoiceDictationDictionaryTerm], [extractVoiceDictationDictionaryCandidates]) on every
 * target, so a term the app accepts or learns is one the server and the web accept or learn. The
 * byte-exact copy lives in `src/commonTest/resources/contract-cases/voice-dictation-dictionary/` with
 * the slock commit in `SOURCE_SHA`, embedded for all targets in [VOICE_DICTATION_DICTIONARY_VECTORS_JSON]
 * (VoiceDictationDictionaryVectorCopyTest keeps the two equal). Open so that
 * VoiceDictationDictionaryVectorIosTest runs the same cases in the iOS simulator run, which picks only
 * `*IosTest` classes. Re-vendor by copying the file at a newer commit, regenerating the embedded copy
 * and re-porting what changed.
 */
open class VoiceDictationDictionaryVectorTest {
    private val vectors: JsonObject by lazy {
        Json.parseToJsonElement(VOICE_DICTATION_DICTIONARY_VECTORS_JSON).jsonObject
    }

    @Test
    fun portAndVectorsComeFromTheSameSlockCommit() {
        assertEquals(VOICE_DICTATION_DICTIONARY_VECTORS_SHA, VOICE_DICTATION_DICTIONARY_SLOCK_SHA)
    }

    @Test
    fun everyTermValidationVectorAgreesAndCoversEveryReason() {
        val cases = vectors.getValue("termValidationCases").jsonArray.map { it.jsonObject }
        assertEquals(20, cases.size, "the fixture's validation cases changed: re-port")
        val seen = mutableSetOf<VoiceDictationDictionaryInvalidReason>()
        val failures =
            cases.mapNotNull { case ->
                val id = case.getValue("id").jsonPrimitive.content
                val expected = case.getValue("expected").jsonObject
                val actual = validateVoiceDictationDictionaryTerm(case.getValue("input").jsonPrimitive.content)
                if (actual is VoiceDictationDictionaryTermValidation.Invalid) seen += actual.reason
                val want =
                    if (expected.getValue("ok").jsonPrimitive.boolean) {
                        VoiceDictationDictionaryTermValidation.Valid(
                            term = expected.getValue("term").jsonPrimitive.content,
                            normalizedTerm = expected.getValue("normalizedTerm").jsonPrimitive.content,
                        )
                    } else {
                        VoiceDictationDictionaryTermValidation.Invalid(
                            checkNotNull(VoiceDictationDictionaryInvalidReason.fromWire(expected.getValue("reason").jsonPrimitive.content)) { id },
                        )
                    }
                if (actual == want) null else "$id: expected $want, got $actual"
            }
        assertEquals(emptyList(), failures)
        assertEquals(VoiceDictationDictionaryInvalidReason.entries.toSet(), seen)
    }

    @Test
    fun everyEditDiffExtractionVectorAgrees() {
        val cases = vectors.getValue("extractCases").jsonArray.map { it.jsonObject }
        assertEquals(32, cases.size, "the fixture's extraction cases changed: re-port")
        val failures =
            cases.mapNotNull { case ->
                val id = case.getValue("id").jsonPrimitive.content
                val existing = case["existingTerms"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                val glossary = case["fixedGlossary"]?.jsonArray?.map { it.jsonPrimitive.content }
                val actual =
                    if (glossary != null) {
                        extractVoiceDictationDictionaryCandidates(
                            dictatedText = case.getValue("dictatedText").jsonPrimitive.content,
                            sentText = case.getValue("sentText").jsonPrimitive.content,
                            existingTerms = existing,
                            fixedGlossary = glossary,
                        )
                    } else {
                        extractVoiceDictationDictionaryCandidates(
                            dictatedText = case.getValue("dictatedText").jsonPrimitive.content,
                            sentText = case.getValue("sentText").jsonPrimitive.content,
                            existingTerms = existing,
                        )
                    }.map { it.term to it.normalizedTerm }
                val expected =
                    case.getValue("expected").jsonArray.map {
                        it.jsonObject.getValue("term").jsonPrimitive.content to it.jsonObject.getValue("normalizedTerm").jsonPrimitive.content
                    }
                if (actual == expected) null else "$id: expected $expected, got $actual"
            }
        assertEquals(emptyList(), failures)
        assertTrue(cases.any { it.getValue("expected").jsonArray.isNotEmpty() })
    }
}
