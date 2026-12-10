package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.runtimeform.v2.ParsedRuntimeFormV2
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Choices
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Sources
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Values
import build.raft.app.data.runtimeform.v2.applyRuntimeFormV2Change
import build.raft.app.data.runtimeform.v2.initialRuntimeFormV2Values
import build.raft.app.data.runtimeform.v2.isRuntimeFormV2FieldVisible
import build.raft.app.data.runtimeform.v2.runtimeFormV2Choices
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * A Create Agent card's `suggestedModel` / `suggestedEffort` (web `suggestedRuntimeModel.ts`, slock
 * #18872, #triage:#822): applied over the form's starting values only where the chosen Computer +
 * runtime offer them, dropped once the person picks another Computer or runtime. Never an error.
 */
@RaftCoreInternalApi data class CreateAgentSuggestedModel(val model: String? = null, val effort: String? = null)

/** The reasoning effort ids a card may suggest; anything else (a newer server's) reads as absent. */
@RaftCoreInternalApi val CreateAgentSuggestedEfforts: List<String> =
    listOf("off", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

/** Lenient read of a wire `suggestedModel`: a trimmed string of 1-200 characters, else null. */
@RaftCoreInternalApi fun createAgentSuggestedModelOrNull(raw: String?): String? =
    raw?.trim()?.takeIf { it.length in 1..200 }

/** Lenient read of a wire `suggestedEffort`: a known effort id, else null. */
@RaftCoreInternalApi fun createAgentSuggestedEffortOrNull(raw: String?): String? =
    raw?.trim()?.takeIf { it in CreateAgentSuggestedEfforts }

/** The suggestion a card carries, or null when it has neither part. */
@RaftCoreInternalApi fun createAgentSuggestedModelOf(model: String?, effort: String?): CreateAgentSuggestedModel? {
    val cleanModel = createAgentSuggestedModelOrNull(model)
    val cleanEffort = createAgentSuggestedEffortOrNull(effort)
    return if (cleanModel == null && cleanEffort == null) null else CreateAgentSuggestedModel(cleanModel, cleanEffort)
}

private const val ModelKey = "model"
private const val EffortKey = "reasoningEffort"

/**
 * Whether the field, shown under [values], lists [value] among its choices. A typed value a combobox
 * would accept does not count, nor does "" (the runtime default): only what the Computer + runtime
 * offer. A field under Advanced does not count either.
 */
private fun offers(
    form: ParsedRuntimeFormV2,
    sources: RuntimeFormV2Sources,
    values: RuntimeFormV2Values,
    key: String,
    value: String
): Boolean {
    val field = form.fields.firstOrNull { it.key == key } ?: return false
    if (field.advanced || !isRuntimeFormV2FieldVisible(field, values, sources)) return false
    val choices = runtimeFormV2Choices(field, sources, values) as? RuntimeFormV2Choices.Select ?: return false
    return value.isNotEmpty() && choices.options.any { it.value == value }
}

/**
 * A card's suggested model and effort laid over the form's starting [values]: the model only where the
 * form lists it, then the effort only where the model the form now holds lists it. A suggested model the
 * form does not list takes its effort with it; an effort alone applies to the form's default model. The
 * suggested model starts at its own default effort, then the suggested effort is applied if offered.
 * Pure: the caller decides when the suggestion still holds.
 */
@RaftCoreInternalApi fun applyCreateAgentSuggestedModel(
    form: ParsedRuntimeFormV2,
    sources: RuntimeFormV2Sources,
    values: RuntimeFormV2Values,
    suggestion: CreateAgentSuggestedModel?
): RuntimeFormV2Values {
    if (suggestion == null) return values
    var next = values
    if (suggestion.model != null) {
        if (!offers(form, sources, next, ModelKey, suggestion.model)) return values
        // The model's own default effort, none carried over from the default model; only where the
        // effort follows the model (the cascade then resets it), an independent effort stays.
        val effortField = form.fields.firstOrNull { it.key == EffortKey }
        val effortFollowsModel = (effortField?.dependsOn ?: effortField?.derivedFrom?.key) == ModelKey
        val withoutEffort = if (effortFollowsModel) next + (EffortKey to JsonNull) else next
        next = applyRuntimeFormV2Change(form, sources, withoutEffort, ModelKey, JsonPrimitive(suggestion.model))
    }
    if (suggestion.effort != null && offers(form, sources, next, EffortKey, suggestion.effort)) {
        next = applyRuntimeFormV2Change(form, sources, next, EffortKey, JsonPrimitive(suggestion.effort))
    }
    return next
}

/**
 * The person's [values] once the suggestion is dropped: their edits stay, but a model or effort still
 * holding what the suggestion put there goes back to the form's default (through the form's own change
 * path, so the effort follows the model).
 */
@RaftCoreInternalApi fun createAgentValuesWithoutSuggestedModel(
    form: ParsedRuntimeFormV2,
    sources: RuntimeFormV2Sources,
    values: RuntimeFormV2Values,
    suggestion: CreateAgentSuggestedModel?
): RuntimeFormV2Values {
    val defaults = initialRuntimeFormV2Values(form, sources)
    val suggested = applyCreateAgentSuggestedModel(form, sources, defaults, suggestion)
    var next = values
    for (key in listOf(ModelKey, EffortKey)) {
        if (suggested[key] != defaults[key] && next[key] == suggested[key]) {
            next = applyRuntimeFormV2Change(form, sources, next, key, defaults[key] ?: JsonNull)
        }
    }
    return next
}
