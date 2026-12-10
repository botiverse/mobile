package build.raft.app.data.runtimeform.v2

import build.raft.app.data.CreateAgentSuggestedModel
import build.raft.app.data.applyCreateAgentSuggestedModel
import build.raft.app.data.createAgentSuggestedEffortOrNull
import build.raft.app.data.createAgentSuggestedModelOrNull
import build.raft.app.data.createAgentValuesWithoutSuggestedModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/**
 * A Create Agent card's suggestedModel / suggestedEffort (slock #18872, #triage:#822), mirroring web
 * `suggestedRuntimeModel.test.ts`: set only where the chosen Computer + runtime offer them, the form's
 * own default otherwise, never an error. Codex's real create form and sources: gpt-5.6-sol (default,
 * efforts up to ultra), gpt-7-preview (low, medium, high, max; default high), gpt-6.2-sol (see source).
 */
class CreateAgentSuggestedModelTest {
    private val form = assertNotNull(parseRuntimeFormV2(CODEX_V3_FORM_JSON))
    private val sources: RuntimeFormV2Sources =
        mapOf(
            "model" to CODEX_V3_MODEL_SOURCE_JSON,
            "reasoningEffort" to CODEX_V3_REASONING_EFFORT_SOURCE_JSON,
            "speed" to CODEX_V3_SPEED_SOURCE_JSON,
            "codexAccess" to CODEX_V3_ACCESS_SOURCE_JSON,
        ).mapValues { (_, json) -> assertNotNull(parseRuntimeFormV2Source(Json.parseToJsonElement(json))) }
    private val initial = initialRuntimeFormV2Values(form, sources)

    private fun apply(model: String? = null, effort: String? = null) =
        applyCreateAgentSuggestedModel(form, sources, initial, CreateAgentSuggestedModel(model, effort))

    private fun RuntimeFormV2Values.pair() = text("model") to text("reasoningEffort")

    @Test
    fun defaultsWithoutASuggestion() {
        assertEquals("gpt-5.6-sol" to "medium", initial.pair())
        assertSame(initial, applyCreateAgentSuggestedModel(form, sources, initial, null))
    }

    @Test
    fun anOfferedModelIsPreselectedAndAnEffortThatModelOffersWithIt() {
        assertEquals("gpt-7-preview" to "high", apply("gpt-7-preview").pair(), "the model's own default effort")
        assertEquals("gpt-7-preview" to "max", apply("gpt-7-preview", "max").pair())
    }

    @Test
    fun anEffortTheModelDoesNotOfferIsDroppedAndTheModelsDefaultStands() {
        assertEquals("gpt-7-preview" to "high", apply("gpt-7-preview", "ultra").pair())
    }

    @Test
    fun aModelTheComputerAndRuntimeDoNotListIsNotApplied() {
        assertEquals("gpt-5.6-sol" to "medium", apply("gpt-unknown-9").pair())
        assertEquals("gpt-5.6-sol" to "medium", apply("").pair(), "Default / empty is not a listed model")
    }

    @Test
    fun anEffortAloneAppliesToTheModelTheDialogStartsOnIfOffered() {
        assertEquals("gpt-5.6-sol" to "low", apply(effort = "low").pair())
        assertEquals("medium", apply(effort = "minimal").text("reasoningEffort"), "codex offers no minimal")
    }

    @Test
    fun anUnlistedModelTakesItsEffortWithIt() {
        assertEquals(initial, apply("gpt-unknown-9", "ultra"))
    }

    @Test
    fun droppingTheSuggestionResetsWhatItSetAndKeepsWhatThePersonChanged() {
        val suggestion = CreateAgentSuggestedModel("gpt-7-preview", "max")
        fun without(values: RuntimeFormV2Values) = createAgentValuesWithoutSuggestedModel(form, sources, values, suggestion).pair()
        val applied = apply("gpt-7-preview", "max")
        assertEquals("gpt-5.6-sol" to "medium", without(applied))
        assertEquals("gpt-5.6-sol" to "low", without(applied + ("reasoningEffort" to JsonPrimitive("low"))))
        assertEquals("gpt-6.2-sol", without(applied + ("model" to JsonPrimitive("gpt-6.2-sol"))).first)
        val modelOnly =
            createAgentValuesWithoutSuggestedModel(form, sources, apply("gpt-7-preview"), CreateAgentSuggestedModel("gpt-7-preview"))
        assertEquals("gpt-5.6-sol" to "medium", modelOnly.pair(), "the suggested model's own default effort goes too")
    }

    @Test
    fun theWireReadsLeniently() {
        assertEquals("gpt-7", createAgentSuggestedModelOrNull("  gpt-7 "))
        assertNull(createAgentSuggestedModelOrNull("   "))
        assertNull(createAgentSuggestedModelOrNull("x".repeat(201)))
        assertEquals("x".repeat(200), createAgentSuggestedModelOrNull("x".repeat(200)))
        assertEquals("ultra", createAgentSuggestedEffortOrNull(" ultra"))
        assertNull(createAgentSuggestedEffortOrNull("galactic"), "an effort a newer server adds reads as absent")
        assertNull(createAgentSuggestedEffortOrNull(null))
    }
}
