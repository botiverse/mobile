package build.raft.app.data.runtimeform.v2

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Server batch 2 (slock #8612) runtimes render on mobile from the server's exact bodies:
 * OpenCode create/edit, retired Kimi CLI / Gemini / Antigravity edit, and the built-in
 * option list the server returns when probing did not succeed.
 */
class RuntimeFormV2Batch2FixturesTest {
    private fun form(json: String) = assertNotNull(parseRuntimeFormV2(json), "parses without falling back to v1")
    private fun source(json: String) = assertNotNull(parseRuntimeFormV2Source(Json.parseToJsonElement(json)))

    @Test
    fun everyBatch2FormParsesWithNothingBlockingAndNoCapabilityGate() {
        for ((name, json) in listOf(
            "opencode.form" to OPENCODE_V2_FORM_JSON,
            "opencode.edit" to OPENCODE_V2_EDIT_JSON,
            "kimi.edit" to KIMI_CLI_V2_EDIT_JSON,
            "gemini.edit" to GEMINI_V2_EDIT_JSON,
            "antigravity.edit" to ANTIGRAVITY_V2_EDIT_JSON,
        )) {
            val parsed = form(json)
            assertTrue(parsed.blockingFieldKeys.isEmpty(), "$name: no unsupported required field")
            assertTrue(parsed.fields.none { it.kind == RuntimeFormV2FieldKind.Unsupported }, "$name: every field kind is known")
        }
    }

    @Test
    fun editFormsPrefillTheStoredValuesAndCanBeSavedUnchanged() {
        for ((name, json, sourceJson) in listOf(
            Triple("opencode.edit", OPENCODE_V2_EDIT_JSON, OPENCODE_V2_FALLBACK_SOURCE_JSON),
            Triple("kimi.edit", KIMI_CLI_V2_EDIT_JSON, KIMI_CLI_V2_FALLBACK_SOURCE_JSON),
            Triple("gemini.edit", GEMINI_V2_EDIT_JSON, GEMINI_V2_SOURCE_JSON),
        )) {
            val edit = form(json)
            val sources = mapOf("model" to source(sourceJson))
            val values = initialRuntimeFormV2Values(edit, sources)
            assertEquals(
                emptyMap(),
                validateRuntimeFormV2(edit, sources, values, editing = true),
                "$name: the stored model must be offered, or the user cannot save without re-picking"
            )
        }
    }

    @Test
    fun openCodeDerivedReasoningEffortHandlesLivePassthroughVariantsAndVariantFreeModels() {
        // Matches slock#20201 opencode.form.json schema and live option-source response.
        val openCodeFormJson =
            """
            {
              "protocolVersion": 2,
              "runtimeId": "opencode",
              "schemaVersion": "opencode.create.v1",
              "requiredClientCapabilities": [],
              "dataSchema": {
                "type": "object",
                "additionalProperties": false,
                "required": ["model"],
                "properties": {
                  "model": { "type": "string", "title": "Model", "minLength": 1, "x-optionSource": "model" },
                  "reasoningEffort": {
                    "type": "string",
                    "title": "Reasoning",
                    "x-optionsFrom": {
                      "field": "model",
                      "attribute": "supportedReasoningEfforts",
                      "defaultAttribute": "defaultReasoningEffort"
                    }
                  },
                  "loadLocalPlugins": { "type": "boolean", "title": "Load local OpenCode plugins and config" },
                  "envVars": { "type": "object", "title": "Environment Variables", "additionalProperties": { "type": "string" } }
                }
              },
              "uiSchema": {
                "order": ["model", "reasoningEffort", "loadLocalPlugins", "envVars"],
                "layout": { "advanced": ["/loadLocalPlugins", "/envVars"] },
                "visibility": [],
                "localization": {
                  "model": { "label": "Model" },
                  "reasoningEffort": {
                    "label": "Reasoning",
                    "choices": {
                      "minimal": { "label": "Minimal", "description": "Very light reasoning for the fastest responses" },
                      "low": { "label": "Low", "description": "Fast responses with lighter reasoning" },
                      "high": { "label": "High", "description": "Greater reasoning depth for complex problems" },
                      "xhigh": { "label": "Extra high", "description": "Extra high reasoning depth for complex problems" }
                    }
                  },
                  "loadLocalPlugins": { "label": "Load local OpenCode plugins and config" },
                  "envVars": { "label": "Environment variables" }
                }
              },
              "capabilities": { "providerKinds": [], "writeOnlyPointers": [], "forbiddenPointers": ["/hostUserState"] },
              "optionSources": {
                "model": {
                  "protocolVersion": 1,
                  "runtimeId": "opencode",
                  "schemaVersion": "opencode.create.v1",
                  "sourceId": "model",
                  "kind": "select",
                  "pointer": "/model"
                }
              }
            }
            """.trimIndent()
        val liveSourceJson =
            """
            {
              "protocolVersion": 1,
              "runtimeId": "opencode",
              "schemaVersion": "opencode.create.v1",
              "sourceId": "model",
              "kind": "select",
              "pointer": "/model",
              "status": "live",
              "defaultValue": "openai/gpt-5.4",
              "options": [
                {
                  "value": "openai/gpt-5.4",
                  "label": "GPT-5.4",
                  "supportedReasoningEfforts": ["none", "minimal", "low", "high", "xhigh", "custom-1"]
                },
                {
                  "value": "opencode/big-pickle",
                  "label": "Big Pickle",
                  "supportedReasoningEfforts": [],
                  "reasoningEffortNone": true
                },
                {
                  "value": "opencode/legacy",
                  "label": "Legacy",
                  "supportedReasoningEfforts": []
                }
              ]
            }
            """.trimIndent()

        val parsed = form(openCodeFormJson)
        val sources = mapOf("model" to source(liveSourceJson))
        val effortField = parsed.fields.single { it.key == "reasoningEffort" }
        val initial = initialRuntimeFormV2Values(parsed, sources)

        // Live OAR-declared variants preserve declared order; known ids get copy labels, passthrough ids keep raw ids.
        val choices = assertIs<RuntimeFormV2Choices.Select>(runtimeFormV2Choices(effortField, sources, initial))
        assertEquals(listOf("none", "minimal", "low", "high", "xhigh", "custom-1"), choices.options.map { it.value })
        assertEquals(listOf("none", "Minimal", "Low", "High", "Extra high", "custom-1"), choices.options.map { it.label })
        assertNull(runtimeFormV2EffortUnavailable(effortField, sources, initial))

        // Selecting passthrough variant "none" validates and submits unchanged.
        val pickedNone = applyRuntimeFormV2Change(parsed, sources, initial, "reasoningEffort", JsonPrimitive("none"))
        assertEquals(emptyMap(), validateRuntimeFormV2(parsed, sources, pickedNone))
        val noneSubmission = runtimeFormV2Submission(parsed, pickedNone, sources)
        assertEquals(JsonPrimitive("none"), noneSubmission["reasoningEffort"])

        // Switching to a variant-free model clears effort to Default and surfaces reasoningEffortNone.
        val onVariantFree = applyRuntimeFormV2Change(parsed, sources, pickedNone, "model", JsonPrimitive("opencode/big-pickle"))
        assertEquals("", onVariantFree.text("reasoningEffort"))
        assertEquals(RuntimeFormV2EffortUnavailable.None, runtimeFormV2EffortUnavailable(effortField, sources, onVariantFree))
        assertEquals(emptyMap(), validateRuntimeFormV2(parsed, sources, onVariantFree))
        assertEquals(JsonNull, runtimeFormV2Submission(parsed, onVariantFree, sources)["reasoningEffort"])

        // Older Computer reporting empty efforts without reasoningEffortNone leaves the field silently hidden.
        val onLegacy = applyRuntimeFormV2Change(parsed, sources, pickedNone, "model", JsonPrimitive("opencode/legacy"))
        assertEquals("", onLegacy.text("reasoningEffort"))
        assertNull(runtimeFormV2EffortUnavailable(effortField, sources, onLegacy))
    }

}
