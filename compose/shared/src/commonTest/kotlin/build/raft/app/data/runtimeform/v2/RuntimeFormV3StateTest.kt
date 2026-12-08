package build.raft.app.data.runtimeform.v2

import build.raft.app.runtimeFormV2ShownErrors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Protocol v3 client state against the server's v3 fixtures (slock #14471): rules show/hide (hidden =
 * not validated, not required, not submitted), conditional required, the reasoning effort as a
 * model-keyed dependent_select with the server's Default, unavailable options, and the submit's
 * protocolVersion. Port of the v3 cases in slock `v3State.test.ts` and the web behaviour tests.
 */
class RuntimeFormV3StateTest {
    private fun form(json: String) = assertNotNull(parseRuntimeFormV2(json), "a v3 form this client renders")
    private fun source(json: String) = assertNotNull(parseRuntimeFormV2Source(Json.parseToJsonElement(json)))
    private fun ParsedRuntimeFormV2.field(key: String) = fields.single { it.key == key }
    private fun RuntimeFormV2Values.with(key: String, value: String) = this + (key to JsonPrimitive(value))

    private fun model(key: String) = RuntimeFormV2Choice(key, key)

    /** Built-in's provider source as the server sends it with saved connections, and a model list per provider. */
    private val builtinSources: RuntimeFormV2Sources = mapOf(
        "provider" to source(BUILTIN_V3_PROVIDER_SAVED_CONNECTIONS_SOURCE_JSON),
        "model" to RuntimeFormV2Source(
            sourceId = "model",
            kind = RuntimeFormV2SourceKind.DependentSelect,
            pointer = "/model",
            dependsOn = "/providerId",
            optionsByValue = mapOf(
                "deepseek" to listOf(model("deepseek/deepseek-v4-pro")),
                "connection:conn-deepseek" to listOf(model("deepseek/deepseek-v4-pro")),
                "connection:conn-gateway" to emptyList(),
                "openai-compatible" to emptyList()
            ),
            defaultValueByValue = mapOf("deepseek" to "deepseek/deepseek-v4-pro", "connection:conn-deepseek" to "deepseek/deepseek-v4-pro"),
            customValueAllowedByValue = mapOf("connection:conn-gateway" to true, "openai-compatible" to true)
        )
    )

    private val codex = form(CODEX_V3_FORM_JSON)
    private val codexSources: RuntimeFormV2Sources = mapOf(
        "model" to source(CODEX_MODEL_LIVE_SOURCE_JSON),
        "reasoningEffort" to source(CODEX_V3_REASONING_EFFORT_SOURCE_JSON),
        "codexAccess" to source(CODEX_V3_ACCESS_SOURCE_JSON)
    )

    @Test
    fun aSavedConnectionHidesTheFieldsItOwnsAndTheyAreNeitherRequiredNorSubmitted() {
        val builtin = form(BUILTIN_V3_FORM_SAVED_CONNECTIONS_JSON)
        val direct = initialRuntimeFormV2Values(builtin, builtinSources)
        assertEquals("deepseek", direct.text("providerId"), "the source's default")
        assertTrue(isRuntimeFormV2FieldVisible(builtin.field("apiKey"), direct, builtinSources))
        assertTrue(isRuntimeFormV2FieldRequired(builtin.field("apiKey"), direct), "required by allOf's else branch")
        assertEquals(mapOf("apiKey" to RuntimeFormV2ErrorCode.Required), validateRuntimeFormV2(builtin, builtinSources, direct))

        val connection = applyRuntimeFormV2Change(builtin, builtinSources, direct.with("apiKey", "sk-typed"), "providerId", JsonPrimitive("connection:conn-deepseek"))
        for (key in listOf("apiKey", "baseUrl", "supportsImageInput")) {
            assertFalse(isRuntimeFormV2FieldVisible(builtin.field(key), connection, builtinSources), "$key hidden while a connection is selected")
        }
        for (key in listOf("contextWindow", "maxOutputTokens")) {
            assertTrue(isRuntimeFormV2FieldVisible(builtin.field(key), connection, builtinSources), "$key: a saved preset connection takes limits like its provider (slock #14754)")
        }
        assertFalse(isRuntimeFormV2FieldRequired(builtin.field("apiKey"), connection))
        assertEquals(emptyMap(), validateRuntimeFormV2(builtin, builtinSources, connection))
        val submitted = runtimeFormV2Submission(builtin, connection, builtinSources)
        assertEquals(JsonPrimitive("connection:conn-deepseek"), submitted["providerId"])
        assertEquals(JsonPrimitive("deepseek/deepseek-v4-pro"), submitted["model"])
        for (key in listOf("apiKey", "baseUrl", "supportsImageInput")) assertFalse(key in submitted, "$key is never submitted for a connection")

        val gateway = applyRuntimeFormV2Change(builtin, builtinSources, connection, "providerId", JsonPrimitive("connection:conn-gateway"))
        assertTrue(isRuntimeFormV2FieldVisible(builtin.field("contextWindow"), gateway, builtinSources), "the gateway connection keeps its limit fields")
        assertFalse(isRuntimeFormV2FieldVisible(builtin.field("baseUrl"), gateway, builtinSources), "but its URL is the connection's")

        val compatible = applyRuntimeFormV2Change(builtin, builtinSources, connection, "providerId", JsonPrimitive("openai-compatible"))
        assertTrue(isRuntimeFormV2FieldVisible(builtin.field("baseUrl"), compatible, builtinSources))
        assertTrue(isRuntimeFormV2FieldRequired(builtin.field("apiKey"), compatible), "off the connection the key is required again")
    }

    @Test
    fun aBoundConnectionInUnavailableOptionsStaysSelectedBlocksTheSaveAndIsNeverRewritten() {
        val edit = form(BUILTIN_V3_EDIT_CONNECTION_UNAVAILABLE_JSON)
        val stored = initialRuntimeFormV2Values(edit, builtinSources)
        assertEquals("connection:conn-off", stored.text("providerId"), "the stored binding, not the source default")
        val provider = edit.field("providerId")
        assertEquals("conn-off", runtimeFormV2UnavailableSelection(provider, builtinSources, stored)?.connectionId)
        assertFalse(isRuntimeFormV2FieldVisible(edit.field("apiKey"), stored, builtinSources), "still a connection: the key stays hidden")
        val errors = validateRuntimeFormV2(edit, builtinSources, stored, editing = true)
        assertEquals(RuntimeFormV2ErrorCode.OptionUnavailable, errors["providerId"])
        assertEquals(RuntimeFormV2ErrorCode.OptionUnavailable, runtimeFormV2ShownErrors(errors, emptySet())["providerId"], "shown before the field is touched")
        assertEquals(
            stored,
            runtimeFormV2ValuesAfterSourceReload(edit, builtinSources, stored, "provider"),
            "a re-probe never resets a value the source lists as unavailable"
        )

        val repicked = applyRuntimeFormV2Change(edit, builtinSources, stored, "providerId", JsonPrimitive("deepseek"))
        val repickedErrors = validateRuntimeFormV2(edit, builtinSources, repicked, editing = true)
        assertNull(repickedErrors["providerId"])
        assertEquals(
            RuntimeFormV2ErrorCode.SecretReentryRequired,
            repickedErrors["apiKey"],
            "the stored secret was bound to the old provider (writeOnlyKeepRequiresUnchanged)"
        )
    }

    @Test
    fun aDisabledModelBlocksOnAListOnlySourceAndIsTakenAsTypedWhereTypingIsAllowed() {
        val claude = form(CLAUDE_V3_FORM_JSON)
        val typedAllowed = source(CLAUDE_MODEL_LIVE_SOURCE_JSON)
        val listOnly = typedAllowed.copy(customValueAllowed = false)
        val values = mapOf("provider" to JsonPrimitive("anthropic"), "model" to JsonPrimitive("claude-opus-9"))
        assertEquals("Claude Opus 9", runtimeFormV2UnavailableSelection(claude.field("model"), mapOf("model" to typedAllowed), values)?.label)
        assertNull(validateRuntimeFormV2(claude, mapOf("model" to typedAllowed), values)["model"])
        assertEquals(RuntimeFormV2ErrorCode.OptionUnavailable, validateRuntimeFormV2(claude, mapOf("model" to listOnly), values)["model"])
        assertEquals(listOf("claude-opus-9"), runtimeFormV2UnavailableChoices(claude.field("model"), mapOf("model" to typedAllowed)).map { it.value })
    }

    @Test
    fun theReasoningEffortFollowsTheModelWithTheServersDefaultAndTheSubmitSaysProtocol3() {
        val values = initialRuntimeFormV2Values(codex, codexSources)
        assertEquals("gpt-5.6-sol", values.text("model"))
        assertEquals("medium", values.text("reasoningEffort"), "the model's default effort")
        val effort = codex.field("reasoningEffort")
        val choices = runtimeFormV2Choices(effort, codexSources, values) as RuntimeFormV2Choices.Select
        assertEquals("" to "Default", choices.options.first().let { it.value to it.label }, "Default is a server option")
        assertEquals("Medium", choices.options.single { it.value == "medium" }.label, "labelled from FieldCopy.choices")

        val default = values.with("reasoningEffort", "")
        assertEquals(emptyMap(), validateRuntimeFormV2(codex, codexSources, default))
        val submitted = runtimeFormV2Submission(codex, default, codexSources)
        assertEquals(JsonPrimitive(""), submitted["reasoningEffort"], "Default is sent as \"\" (stored as null)")
        val body = JsonObject(emptyMap()).withRuntimeFormV2(RuntimeFormV2SubmitBody(codex.runtimeId, submitted, codex.protocolVersion))
        assertEquals(JsonPrimitive(3), body.getValue("formDefinitionRef").jsonObject["protocolVersion"])

        // slock #15508: a chosen effort the new model still lists is kept; one it does not list takes its default.
        val preview = applyRuntimeFormV2Change(codex, codexSources, values, "model", JsonPrimitive("gpt-7-preview"))
        assertEquals("medium", preview.text("reasoningEffort"), "still offered by the new model: kept")
        val ultra = applyRuntimeFormV2Change(codex, codexSources, values, "reasoningEffort", JsonPrimitive("ultra"))
        assertEquals("high", applyRuntimeFormV2Change(codex, codexSources, ultra, "model", JsonPrimitive("gpt-7-preview")).text("reasoningEffort"), "not offered: the new model's default")
    }

    @Test
    fun onEditAStoredNullOrAbsentEffortStaysDefaultAlsoAcrossAModelChangeCreateTakesTheModelsDefault() {
        // slock #14569 (c4172b9f) v3State.test.ts "v3 effort on edit…", on the Codex v3 form.
        val withDefault = listOf(RuntimeFormV2Choice("", "Default"), RuntimeFormV2Choice("low", "low"), RuntimeFormV2Choice("high", "high"))
        val src = codexSources + (
            "reasoningEffort" to RuntimeFormV2Source(
                sourceId = "reasoningEffort",
                kind = RuntimeFormV2SourceKind.DependentSelect,
                pointer = "/reasoningEffort",
                dependsOn = "/model",
                optionsByValue = mapOf("gpt-5.6-sol" to withDefault, "gpt-7-preview" to withDefault),
                defaultValueByValue = mapOf("gpt-5.6-sol" to "high", "gpt-7-preview" to "low")
            )
        )
        val create = initialRuntimeFormV2Values(codex, src)
        assertEquals("gpt-5.6-sol", create.text("model"))
        assertEquals("high", create.text("reasoningEffort"), "create starts at the model's default")
        val effort = codex.field("reasoningEffort")
        for (stored in listOf<Map<String, JsonElement>>(mapOf("reasoningEffort" to JsonNull), emptyMap())) {
            val edit = codex.copy(values = JsonObject(mapOf("model" to JsonPrimitive("gpt-5.6-sol")) + stored))
            val values = initialRuntimeFormV2Values(edit, src)
            assertEquals(JsonPrimitive(""), values["reasoningEffort"], "$stored: the server's Default, not defaultValueByValue")
            assertTrue(isRuntimeFormV2FieldVisible(effort, values, src), "$stored")
            assertEquals(emptyMap(), validateRuntimeFormV2(edit, src, values, editing = true), "$stored")
            assertEquals(JsonPrimitive(""), runtimeFormV2Submission(edit, values, src)["reasoningEffort"], "$stored: saved untouched, still Default")
            assertEquals(
                "",
                applyRuntimeFormV2Change(edit, src, values, "model", JsonPrimitive("gpt-7-preview")).text("reasoningEffort"),
                "$stored: a model change keeps Default (listed for the new model, slock #15508)"
            )
        }
        val created = applyRuntimeFormV2Change(codex, src, create, "reasoningEffort", JsonPrimitive("high"))
        assertEquals(
            "high",
            applyRuntimeFormV2Change(codex, src, created, "model", JsonPrimitive("gpt-7-preview")).text("reasoningEffort"),
            "a chosen effort the new model lists is kept, not reset to its default (low)"
        )
        val explicit = codex.copy(values = JsonObject(mapOf("model" to JsonPrimitive("gpt-5.6-sol"), "reasoningEffort" to JsonPrimitive("low"))))
        assertEquals("low", initialRuntimeFormV2Values(explicit, src).text("reasoningEffort"), "a stored effort is kept")
        // A branch the saved agent is not on (no stored model, e.g. Pi's "configured" model while it uses a
        // provider): the effort there does not apply, so it starts as on create, not at Default.
        val offBranch = codex.copy(values = JsonObject(mapOf("envVars" to JsonObject(emptyMap()))))
        assertEquals(create.text("reasoningEffort"), initialRuntimeFormV2Values(offBranch, src).text("reasoningEffort"))
    }

    @Test
    fun aModelWithoutEffortsHidesTheOptionalEffortWhichIsThenLeftOutOrKeptAsStored() {
        val values = initialRuntimeFormV2Values(codex, codexSources)
        for (model in listOf("gpt-5.5", "my-org/typed-model")) {
            val next = applyRuntimeFormV2Change(codex, codexSources, values, "model", JsonPrimitive(model))
            assertFalse(isRuntimeFormV2FieldVisible(codex.field("reasoningEffort"), next, codexSources), "$model has no effort key")
            assertEquals(emptyMap(), validateRuntimeFormV2(codex, codexSources, next), model)
            assertFalse("reasoningEffort" in runtimeFormV2Submission(codex, next, codexSources), "$model: nothing stored, nothing sent")
        }

        val edit = form(CODEX_V3_EDIT_JSON)
        val stored = initialRuntimeFormV2Values(edit, codexSources)
        assertEquals("my-org/codex-custom", stored.text("model"))
        assertFalse(isRuntimeFormV2FieldVisible(edit.field("reasoningEffort"), stored, codexSources))
        assertEquals(emptyMap(), validateRuntimeFormV2(edit, codexSources, stored, editing = true))
        assertEquals(JsonPrimitive("high"), runtimeFormV2Submission(edit, stored, codexSources)["reasoningEffort"], "an edit submits the stored effort unchanged")
    }

    /**
     * Codex speed (slock #15382, #15565, README "Codex speed"): Fast mode and the Speed menu are mutually
     * exclusive per model through `uiSchema.rules` on the model. A model with two or more fast tiers
     * (gpt-6.2-astra) HIDEs fastMode and SHOWs speed (Standard "" first, then each tier); a model with
     * zero fast tiers (gpt-5-mini) hides both; any other model shows only fastMode. The model list is the
     * bundled fallback, the one Codex source fixture that lists GPT-6.2 Astra.
     */
    private val codexSpeedSources: RuntimeFormV2Sources = codexSources + mapOf(
        "model" to source(CODEX_V2_FALLBACK_SOURCE_JSON),
        "speed" to source(CODEX_V3_SPEED_SOURCE_JSON)
    )

    @Test
    fun codexFastModeAndSpeedAreMutuallyExclusivePerModel() {
        val speed = codex.field("speed")
        val fastMode = codex.field("fastMode")
        assertEquals(RuntimeFormV2FieldKind.DependentSelect, speed.kind)
        assertEquals("model", speed.dependsOn)
        assertFalse(speed.required, "speed is optional")
        assertEquals(RuntimeFormV3Effect.Show, speed.rule?.effect)
        assertEquals(RuntimeFormV3Scope("model"), speed.rule?.condition?.scope)
        assertEquals(RuntimeFormV3Effect.Hide, fastMode.rule?.effect)
        assertEquals(RuntimeFormV3Scope("model"), fastMode.rule?.condition?.scope)

        val initial = initialRuntimeFormV2Values(codex, codexSpeedSources)
        val astra = applyRuntimeFormV2Change(codex, codexSpeedSources, initial, "model", JsonPrimitive("gpt-6.2-astra"))
        assertTrue(isRuntimeFormV2FieldVisible(speed, astra, codexSpeedSources), "multi-tier model: speed shown")
        assertFalse(isRuntimeFormV2FieldVisible(fastMode, astra, codexSpeedSources), "multi-tier model: fastMode hidden")
        val tiers = runtimeFormV2Choices(speed, codexSpeedSources, astra) as RuntimeFormV2Choices.Select
        assertEquals(
            listOf(
                "" to "Standard · Default speed",
                "priority" to "Fast · 2x speed, increased usage",
                "ultrafast" to "Ultrafast · Up to 4.5x speed, uses more of your plan"
            ),
            tiers.options.map { it.value to it.label },
            "Standard as \"\" first, then each fast tier, labelled as Codex names them"
        )
        assertEquals("", astra.text("speed"), "Standard is the default")
        assertEquals(emptyMap(), validateRuntimeFormV2(codex, codexSpeedSources, astra))
        val submitted = runtimeFormV2Submission(codex, astra, codexSpeedSources)
        assertEquals(JsonPrimitive(""), submitted["speed"])
        assertFalse("fastMode" in submitted, "hidden fastMode is not submitted")
        val ultra = applyRuntimeFormV2Change(codex, codexSpeedSources, astra, "speed", JsonPrimitive("ultrafast"))
        assertEquals(JsonPrimitive("ultrafast"), runtimeFormV2Submission(codex, ultra, codexSpeedSources)["speed"])

        for (model in listOf("gpt-6.2-sol", "gpt-5.6-sol", "my-org/typed-model")) {
            val other = applyRuntimeFormV2Change(codex, codexSpeedSources, ultra, "model", JsonPrimitive(model))
            assertTrue(isRuntimeFormV2FieldVisible(fastMode, other, codexSpeedSources), "$model: fastMode shown")
            assertFalse(isRuntimeFormV2FieldVisible(speed, other, codexSpeedSources), "$model: speed hidden")
            assertEquals(emptyMap(), validateRuntimeFormV2(codex, codexSpeedSources, other), model)
            assertFalse("speed" in runtimeFormV2Submission(codex, other, codexSpeedSources), "$model: hidden speed is not submitted")
        }
    }

    /**
     * slock `codex.speed.conformance.v3.json` (#15565), run as slock v3State.test.ts runs it: the model
     * source lists a single-tier, a multi-tier and a zero-tier model; the effort source has no keys.
     */
    @Test
    fun codexSpeedConformanceCases() {
        val spec = Json.parseToJsonElement(CODEX_V3_SPEED_CONFORMANCE_JSON).jsonObject
        assertEquals("codex.form.v3.json", spec.getValue("form").jsonPrimitive.content)
        assertEquals("codex.option-source.speed.v3.json", spec.getValue("sources").jsonObject.getValue("speed").jsonPrimitive.content)
        assertEquals("codex.option-source.codex-access.v3.json", spec.getValue("sources").jsonObject.getValue("codexAccess").jsonPrimitive.content)
        val src: RuntimeFormV2Sources = mapOf(
            "model" to RuntimeFormV2Source(
                sourceId = "model",
                kind = RuntimeFormV2SourceKind.Select,
                pointer = "/model",
                status = "live",
                customValueAllowed = true,
                options = listOf(
                    RuntimeFormV2Choice("gpt-6.2-sol", "GPT-6.2-Sol"),
                    RuntimeFormV2Choice("gpt-6.2-astra", "GPT-6.2-Astra"),
                    RuntimeFormV2Choice("gpt-5-mini", "GPT-5 Mini")
                ),
                defaultValue = "gpt-6.2-sol"
            ),
            "reasoningEffort" to RuntimeFormV2Source(
                sourceId = "reasoningEffort",
                kind = RuntimeFormV2SourceKind.DependentSelect,
                pointer = "/reasoningEffort",
                dependsOn = "/model",
                status = "live",
                optionsByValue = emptyMap()
            ),
            "speed" to source(CODEX_V3_SPEED_SOURCE_JSON),
            "codexAccess" to source(CODEX_V3_ACCESS_SOURCE_JSON)
        )
        val base = Json.parseToJsonElement(CODEX_V3_FORM_JSON).jsonObject
        val cases = spec.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(7, cases.size)
        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val editing = case.getValue("editing").jsonPrimitive.boolean
            val body = if (editing) JsonObject(base + ("values" to case.getValue("storedValues"))) else base
            val parsed = assertNotNull(parseRuntimeFormV2(body), name)
            var values = initialRuntimeFormV2Values(parsed, src)
            for (change in case.getValue("changes").jsonArray) {
                val (key, next) = change.jsonArray
                values = applyRuntimeFormV2Change(parsed, src, values, key.jsonPrimitive.content, next)
            }
            for (key in case.getValue("expectedVisible").jsonArray.map { it.jsonPrimitive.content }) {
                assertTrue(isRuntimeFormV2FieldVisible(parsed.field(key), values, src), "$name: $key visible")
            }
            for (key in case.getValue("expectedHidden").jsonArray.map { it.jsonPrimitive.content }) {
                assertFalse(isRuntimeFormV2FieldVisible(parsed.field(key), values, src), "$name: $key hidden")
            }
            assertEquals(emptyMap(), validateRuntimeFormV2(parsed, src, values, editing = editing), name)
            assertEquals(case.getValue("expectedSubmission"), runtimeFormV2Submission(parsed, values, src), name)
        }
    }

    @Test
    fun refreshingASourceNamesTheSourcesKeyedByItsField() {
        assertEquals(listOf("reasoningEffort", "speed"), runtimeFormV2DependentSourceIds(codex, "model").sorted())
        assertEquals(emptyList(), runtimeFormV2DependentSourceIds(codex, "reasoningEffort"))
        val pi = form(PI_V3_FORM_JSON)
        assertEquals(listOf("reasoningEffort"), runtimeFormV2DependentSourceIds(pi, "model"))
        assertEquals(emptyList(), runtimeFormV2DependentSourceIds(pi, "provider"))
        val piSdk = form(PI_SDK_V3_EDIT_JSON)
        assertEquals(listOf("providerModel"), runtimeFormV2DependentSourceIds(piSdk, "provider"))
        assertEquals(listOf("providerReasoningEffort"), runtimeFormV2DependentSourceIds(piSdk, "providerModel"))
        assertEquals(listOf("reasoningEffort"), runtimeFormV2DependentSourceIds(piSdk, "model"))
    }

    @Test
    fun theV2SubmitStaysProtocol2() {
        val v2 = assertNotNull(parseRuntimeFormV2(CODEX_V2_FORM_JSON))
        assertEquals(RUNTIME_FORM_V2_PROTOCOL_VERSION, v2.protocolVersion)
        val body = JsonObject(emptyMap()).withRuntimeFormV2(RuntimeFormV2SubmitBody(v2.runtimeId, JsonObject(emptyMap()), v2.protocolVersion))
        assertEquals(JsonPrimitive(2), body.getValue("formDefinitionRef").jsonObject["protocolVersion"])
    }
}
