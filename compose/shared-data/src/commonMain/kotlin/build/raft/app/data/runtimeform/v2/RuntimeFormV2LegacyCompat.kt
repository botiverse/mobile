package build.raft.app.data.runtimeform.v2

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.RaftClientTraceEvents
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Isolated legacy compatibility adapter for `runtime_form` `protocolVersion == 2` (pre-2026-11-12
 * self-hosted servers; cloud production retired v2 read routes in `slock#17899` / `v1.71.2`).
 *
 * Keeps all v2-only semantics out of the main v3 parser and state machine so dropping v2 support
 * later is a single-step deletion: remove this file and delete the marked compatibility hooks in
 * [RuntimeFormV2Parser.kt] and [RuntimeFormV2State.kt].
 *
 * Covers the four v2-only protocol constructs that v3 replaced:
 * 1. `uiSchema.visibility` (replaced by v3 `uiSchema.rules` SHOW/HIDE)
 * 2. `x-optionsFrom` / `DerivedSelect` (replaced by v3 `x-optionSource` `dependent_select`)
 * 3. `x-connectionOwned` (replaced by v3 HIDE rule + `dataSchema.allOf` conditional required)
 * 4. `Option.unavailable` on a selected connection (replaced by v3 `OptionSource.unavailableOptions`)
 */
@Deprecated(
    message = "Legacy runtime_form protocolVersion=2 compatibility for pre-2026-11-12 self-hosted servers; delete this file when dropping v2 support."
)
internal object RuntimeFormV2LegacyCompat {
    /** Parses a legacy `protocolVersion == 2` runtime form definition. */
    fun parseForm(root: JsonObject): ParsedRuntimeFormV2? {
        if (!clientMeetsRequiredCapabilities(root["requiredClientCapabilities"])) return null
        val dataSchema = root["dataSchema"] as? JsonObject ?: return null
        val properties = dataSchema["properties"] as? JsonObject ?: return null

        val uiSchema = root["uiSchema"] as? JsonObject ?: JsonObject(emptyMap())
        val layout = uiSchema["layout"] as? JsonObject ?: JsonObject(emptyMap())
        val localization = uiSchema["localization"] as? JsonObject ?: JsonObject(emptyMap())
        val required = dataSchema["required"].stringList().toSet()
        val advanced = layout["advanced"].stringList().mapNotNull(::propertyKey).toSet()
        val optionSources = parseRuntimeFormOptionSources(root["optionSources"])

        val visibility = linkedMapOf<String, MutableList<RuntimeFormV2VisibleWhen>>()
        (uiSchema["visibility"] as? JsonArray)?.forEach { rule ->
            if (rule !is JsonObject) return@forEach
            val condition = rule["when"] as? JsonObject ?: return@forEach
            val key = propertyKey(rule["pointer"].stringOrNull()) ?: return@forEach
            val on = propertyKey(condition["pointer"].stringOrNull()) ?: return@forEach
            visibility.getOrPut(key) { mutableListOf() } += RuntimeFormV2VisibleWhen(on, condition["in"].stringList())
        }

        val declaredOrder = uiSchema["order"].stringList().filter { it in properties }
        val order = LinkedHashSet(declaredOrder + properties.keys)

        val fields = order.mapNotNull { key ->
            val schema = properties[key] as? JsonObject ?: return@mapNotNull null
            val copy = localization[key] as? JsonObject ?: JsonObject(emptyMap())
            val source = schema[RUNTIME_FORM_V2_OPTION_SOURCE_KEY].stringOrNull()?.let { optionSources[it] }
            val derived = parseDerivedFrom(schema[RUNTIME_FORM_V2_OPTIONS_FROM_KEY], properties)
            RuntimeFormV2Field(
                key = key,
                kind = runtimeFormFieldKind(schema, source, derived),
                required = key in required,
                advanced = key in advanced,
                label = copy["label"].stringOrNull() ?: schema["title"].stringOrNull() ?: key,
                hint = copy["hint"].stringOrNull()?.takeIf { it.isNotEmpty() },
                placeholder = copy["placeholder"].stringOrNull()?.takeIf { it.isNotEmpty() },
                optionSourceId = source?.sourceId,
                dependsOn = source?.dependsOn,
                derivedFrom = derived,
                visibleWhen = visibility[key].orEmpty(),
                choices = parseRuntimeFormChoiceCopy(copy["choices"]),
                connectionOwned = schema[RUNTIME_FORM_V2_CONNECTION_OWNED_KEY].booleanOrNullStrict() == true,
                rule = null,
                requiredWhen = emptyList()
            )
        }

        return ParsedRuntimeFormV2(
            runtimeId = root["runtimeId"].stringOrNull() ?: "",
            schemaVersion = root["schemaVersion"].stringOrNull() ?: "",
            fields = fields,
            optionSources = optionSources,
            blockingFieldKeys = fields.filter { it.kind == RuntimeFormV2FieldKind.Unsupported && it.required }.map { it.key },
            values = root["values"] as? JsonObject,
            revision = root["revision"].stringOrNull()?.takeIf { it.isNotEmpty() },
            writeOnlyKeepRequiresUnchanged = parseRuntimeFormKeepRequiresUnchanged(root["writeOnlyKeepRequiresUnchanged"], fields),
            protocolVersion = RUNTIME_FORM_V2_PROTOCOL_VERSION
        )
    }

    private fun parseDerivedFrom(value: JsonElement?, properties: JsonObject): RuntimeFormV2DerivedFrom? {
        val from = value as? JsonObject ?: return null
        val field = from["field"].stringOrNull() ?: return null
        val attribute = from["attribute"].stringOrNull() ?: return null
        if (field !in properties) return null
        return RuntimeFormV2DerivedFrom(field, attribute, from["defaultAttribute"].stringOrNull())
    }

    /** Legacy `uiSchema.visibility` evaluation (v3 uses `uiSchema.rules` SHOW/HIDE). */
    fun isHiddenByVisibility(
        field: RuntimeFormV2Field,
        values: RuntimeFormV2Values,
        sources: RuntimeFormV2Sources?
    ): Boolean {
        if (field.visibleWhen.isEmpty()) return false
        return !field.visibleWhen.all { visibility ->
            visibilityValuesOf(visibility.key, values, sources).any { it in visibility.values }
        }
    }

    private fun visibilityValuesOf(key: String, values: RuntimeFormV2Values, sources: RuntimeFormV2Sources?): List<String> {
        val raw = values.text(key)
        val source = sources?.values?.firstOrNull { it.pointer == "/$key" && it.options != null } ?: return listOf(raw)
        val underlying = source.options?.firstOrNull { it.value == raw }?.underlyingProviderId
        return if (underlying != null) listOf(raw, underlying) else listOf(raw)
    }

    /** Legacy `x-optionsFrom` (`DerivedSelect`) choices derived from the selected parent option. */
    fun derivedSelectChoices(
        field: RuntimeFormV2Field,
        selectedOption: (key: String) -> RuntimeFormV2Choice?
    ): RuntimeFormV2Choices? {
        val from = field.derivedFrom ?: return null
        val selected = selectedOption(from.key)
        val options = (selected?.attributes?.get(from.attribute) as? JsonArray)
            ?.mapNotNull { it.stringOrNull() }
            ?.map { RuntimeFormV2Choice(it, it).labelledFor(field) }
            .orEmpty()
        return RuntimeFormV2Choices.Select(options, allowEmpty = true)
    }

    /** Legacy `x-optionsFrom` (`DerivedSelect`) default value from `defaultAttribute`. */
    fun derivedSelectDefault(
        field: RuntimeFormV2Field,
        selectedOption: (key: String) -> RuntimeFormV2Choice?
    ): JsonElement {
        val from = field.derivedFrom
        val selected = from?.let { selectedOption(it.key) }
        val fallback = from?.defaultAttribute?.let { selected?.attributes?.get(it) }.stringOrNull()
        return JsonPrimitive(fallback ?: "")
    }

    /** Legacy `x-optionsFrom` reasoning effort unavailable reason on the selected model option. */
    fun derivedEffortUnavailable(
        field: RuntimeFormV2Field,
        selectedOption: (key: String) -> RuntimeFormV2Choice?
    ): RuntimeFormV2EffortUnavailable? {
        val from = field.derivedFrom
        if (field.kind != RuntimeFormV2FieldKind.DerivedSelect || from?.attribute != "supportedReasoningEfforts") return null
        val selected = selectedOption(from.key) ?: return null
        val levels = selected.attributes[from.attribute] as? JsonArray
        if (levels != null && levels.any { it.stringOrNull() != null }) return null
        selected.reasoningEffortUnavailableReason?.let { return RuntimeFormV2EffortUnavailable.Unreadable(it) }
        return if (selected.reasoningEffortNone) RuntimeFormV2EffortUnavailable.None else null
    }

    /** Legacy `DerivedSelect` submits empty string as JSON null. */
    fun emptySubmissionValue(field: RuntimeFormV2Field): JsonElement =
        if (field.kind == RuntimeFormV2FieldKind.DerivedSelect) JsonNull else JsonPrimitive("")

    /** Legacy `x-connectionOwned`: resets connection-owned fields when toggling onto/off a connection. */
    fun resetConnectionOwnedOnToggle(
        form: ParsedRuntimeFormV2,
        sources: RuntimeFormV2Sources,
        before: RuntimeFormV2Values,
        next: MutableMap<String, JsonElement>,
        defaultFor: (RuntimeFormV2Field) -> JsonElement
    ) {
        if (runtimeFormV2ConnectionActive(form, sources, next) != runtimeFormV2ConnectionActive(form, sources, before)) {
            for (field in form.fields) {
                if (field.connectionOwned) next[field.key] = defaultFor(field)
            }
        }
    }

    /** Legacy `x-connectionOwned`: field is managed by an active saved provider connection. */
    fun isConnectionOwnedActive(field: RuntimeFormV2Field, connectionActive: Boolean): Boolean =
        connectionActive && field.connectionOwned

    /** Legacy `Option.unavailable`: true when a selected saved connection carries `unavailable: true`. */
    fun isSelectedConnectionUnavailable(
        field: RuntimeFormV2Field,
        sources: RuntimeFormV2Sources,
        values: RuntimeFormV2Values,
        connectionActive: Boolean
    ): Boolean = connectionActive && runtimeFormV2SelectedConnection(field, sources, values)?.unavailable == true

    private val telemetryDedupLock = SynchronizedObject()
    private val reportedLegacyV2Keys = mutableSetOf<String>()

    /**
     * Builds the `mobile.runtime_form.legacy_v2_hit` trace payload for a `protocolVersion == 2`
     * form so we can measure real-world hits against pre-2026-11-12 self-hosted servers before
     * deleting this file (`dm:@artin:#109`).
     */
    fun legacyV2HitAttrs(form: ParsedRuntimeFormV2, mode: String): JsonObject =
        buildJsonObject {
            put("protocol_version", form.protocolVersion)
            put("runtime_id", form.runtimeId)
            put("mode", mode)
            put("has_legacy_visibility", form.fields.any { it.visibleWhen.isNotEmpty() })
            put("has_legacy_options_from", form.fields.any { it.kind == RuntimeFormV2FieldKind.DerivedSelect })
            put("has_legacy_connection_owned", form.fields.any { it.connectionOwned })
        }

    /**
     * Emits `mobile.runtime_form.legacy_v2_hit` at most once per `(serverId, runtimeId, mode)` per
     * process session when a server serves a legacy `protocolVersion == 2` runtime form.
     */
    fun recordLegacyV2HitIfNeeded(
        serverId: ServerId,
        form: ParsedRuntimeFormV2,
        mode: String,
        emit: (String, JsonObject) -> Unit = RaftClientTraceEvents::emitRuntimeFormLegacyV2Hit,
    ): Boolean {
        if (form.protocolVersion != RUNTIME_FORM_V2_PROTOCOL_VERSION) return false
        val normalizedServer = serverId.value.trim()
        if (normalizedServer.isEmpty()) return false
        val key = "$normalizedServer:${form.runtimeId}:$mode"
        val firstHit = synchronized(telemetryDedupLock) { reportedLegacyV2Keys.add(key) }
        if (!firstHit) return false
        emit(normalizedServer, legacyV2HitAttrs(form, mode))
        return true
    }

    internal fun resetLegacyV2HitTelemetryForTest() {
        synchronized(telemetryDedupLock) { reportedLegacyV2Keys.clear() }
    }
}

@Deprecated("Legacy runtime_form protocolVersion=2 telemetry; remove with RuntimeFormV2LegacyCompat.")
@RaftCoreInternalApi
fun recordLegacyRuntimeFormV2HitIfNeeded(
    serverId: ServerId,
    form: ParsedRuntimeFormV2,
    mode: String,
    emit: (String, JsonObject) -> Unit = RaftClientTraceEvents::emitRuntimeFormLegacyV2Hit,
): Boolean {
    @Suppress("DEPRECATION")
    return RuntimeFormV2LegacyCompat.recordLegacyV2HitIfNeeded(serverId, form, mode, emit)
}

@Deprecated("Legacy runtime_form protocolVersion=2 telemetry test hook; remove with RuntimeFormV2LegacyCompat.")
@RaftCoreInternalApi
fun resetLegacyRuntimeFormV2HitTelemetryForTest() {
    @Suppress("DEPRECATION")
    RuntimeFormV2LegacyCompat.resetLegacyV2HitTelemetryForTest()
}
