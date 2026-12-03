package build.raft.app.data.runtimeform.v2

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Server batch 4 (slock #8647, #17967):
 * - External `pi` CLI (`pi.create.v2`) uses the Computer's own Pi auth.json and exposes `model`,
 *   `reasoningEffort`, and `envVars` only (no inline `pi-builtin` provider or API key fields).
 * - Legacy `pi-sdk` (`pi-sdk.edit.v1`) retains the `provider` ("configured" vs `pi-builtin`
 *   providers like DeepSeek), `apiKey`, `providerModel`, and `providerReasoningEffort` fields.
 */
class RuntimeFormV2PiFixturesTest {
    private fun form(json: String) = assertNotNull(parseRuntimeFormV2(json), "parses without falling back to v1")
    private fun source(json: String) = assertNotNull(parseRuntimeFormV2Source(Json.parseToJsonElement(json)))

    private val pi = form(PI_V2_FORM_JSON)
    private val piSources = mapOf(
        "model" to source(PI_V2_FALLBACK_SOURCE_JSON)
    )
    private val piSdkSources = mapOf(
        "provider" to source(PI_SDK_V2_PROVIDER_SOURCE_JSON),
        "model" to source(PI_V2_FALLBACK_SOURCE_JSON),
        "providerModel" to source(PI_SDK_V2_PROVIDER_MODEL_SOURCE_JSON)
    )

    @Test
    fun everyPiAndPiSdkFormParsesWithNothingBlocking() {
        for (
            (name, json) in listOf(
                "pi.form" to PI_V2_FORM_JSON,
                "pi.edit" to PI_V2_EDIT_JSON,
                "pi.edit.configured" to PI_V2_EDIT_CONFIGURED_JSON,
                "pi-sdk.edit" to PI_SDK_V2_EDIT_JSON
            )
        ) {
            val parsed = form(json)
            assertTrue(parsed.blockingFieldKeys.isEmpty(), "$name: no unsupported required field")
            assertTrue(parsed.fields.none { it.kind == RuntimeFormV2FieldKind.Unsupported }, "$name: every field kind is known")
        }
    }

    @Test
    fun externalPiCliFormHidesInlinePiBuiltinProviderFields() {
        assertEquals("pi", pi.runtimeId)
        assertEquals("pi.create.v2", pi.schemaVersion)
        assertEquals(listOf("model", "reasoningEffort", "envVars"), pi.fields.map { it.key })

        for ((name, json) in listOf("pi.edit" to PI_V2_EDIT_JSON, "pi.edit.configured" to PI_V2_EDIT_CONFIGURED_JSON)) {
            val edit = form(json)
            assertEquals("pi.create.v2", edit.schemaVersion, name)
            assertEquals(listOf("model", "reasoningEffort", "envVars"), edit.fields.map { it.key }, name)
            val values = initialRuntimeFormV2Values(edit, piSources)
            assertEquals("my-org/pi-custom", values.text("model"), "$name: a typed model stays typed")
            assertEquals(emptyMap(), validateRuntimeFormV2(edit, piSources, values, editing = true), name)
        }
    }

    @Test
    fun piSdkEditRetainsPiBuiltinProviderAndPrefillsWriteOnlyKeyBlank() {
        val edit = form(PI_SDK_V2_EDIT_JSON)
        assertEquals("pi-sdk", edit.runtimeId)
        assertEquals("pi-sdk.edit.v1", edit.schemaVersion)
        assertTrue("provider" in edit.fields.map { it.key })
        assertTrue("apiKey" in edit.fields.map { it.key })
        assertTrue("providerModel" in edit.fields.map { it.key })
        val values = initialRuntimeFormV2Values(edit, piSdkSources)
        assertEquals("deepseek", values.text("provider"))
        assertEquals("", values.text("apiKey"), "pi-sdk.edit: the key is write-only")
        assertEquals(emptyMap(), validateRuntimeFormV2(edit, piSdkSources, values, editing = true))
    }
}
