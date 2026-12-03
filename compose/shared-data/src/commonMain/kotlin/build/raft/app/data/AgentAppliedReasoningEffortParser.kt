package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

private val ActivityReasoningEffortRegex = Regex("^[a-z0-9][a-z0-9._-]{0,31}$")

/**
 * Ordered canonical reasoning effort scale from lowest to highest (shared `REASONING_EFFORT_ORDER`,
 * `packages/shared/src/runtimeConfigPrimitives.ts`, botiverse/slock #18001).
 */
private val CanonicalReasoningEffortOrder: List<String> =
    listOf("off", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

/**
 * Shared `parseActivityReasoningEffort` (`packages/shared/src/runtimeConfigPrimitives.ts`,
 * botiverse/slock #18001): parses an untrusted live `appliedReasoningEffort` carrier from REST or
 * realtime JSON. Keeps only a valid runtime-native effort id (`^[a-z0-9][a-z0-9._-]{0,31}$`, e.g.
 * `low`, `medium`, `high`, `xhigh`, `max`); anything else returns null.
 */
@RaftCoreInternalApi fun parseAgentAppliedReasoningEffort(element: JsonElement?): String? {
    val primitive = element as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return normalizeAgentAppliedReasoningEffort(primitive.content)
}

/** Keeps a valid runtime-native reasoning effort id, normalizing blank or invalid values to null. */
@RaftCoreInternalApi fun normalizeAgentAppliedReasoningEffort(value: String?): String? =
    value?.takeIf { ActivityReasoningEffortRegex.matches(it) }

/**
 * Shared `isLowerReasoningEffort` (`packages/shared/src/runtimeConfigPrimitives.ts`,
 * botiverse/slock #18001): true when both [requested] and [actual] are known canonical effort
 * levels and [actual] is strictly lower than [requested].
 */
@RaftCoreInternalApi fun isLowerReasoningEffort(requested: String, actual: String): Boolean {
    val requestedRank = CanonicalReasoningEffortOrder.indexOf(requested)
    val actualRank = CanonicalReasoningEffortOrder.indexOf(actual)
    return requestedRank > 0 && actualRank != -1 && actualRank < requestedRank
}
