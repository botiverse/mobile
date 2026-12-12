package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Display-only entry from `GET /api/servers/:id/machines` `suggestedRuntimeVersions.runtimes`
 * (`botiverse/slock` `#18925`, `docs/contracts/suggested-runtime-versions.md`).
 *
 * Only `version` and `reason` are retained; upgrade requests never read these entries.
 */
@RaftCoreInternalApi data class SuggestedRuntimeVersionEntry(
    val version: String,
    val reason: String,
)

/**
 * Validated OAR suggested CLI versions manifest served on `GET /api/servers/:id/machines`
 * behind global flag `suggested_runtime_versions_live_v0` (`botiverse/slock` `#18925`).
 */
@RaftCoreInternalApi data class SuggestedRuntimeVersionsManifest(
    val schemaVersion: Int,
    val updatedAt: String,
    val runtimes: Map<String, SuggestedRuntimeVersionEntry>,
)

private val SUGGESTED_STRICT_SEMVER_PATTERN =
    Regex("""^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z.-]+)?$""")

private fun isValidSuggestedSemver(version: String): Boolean {
    val match = SUGGESTED_STRICT_SEMVER_PATTERN.matchEntire(version) ?: return false
    return match.groupValues[1].toLongOrNull() != null &&
        match.groupValues[2].toLongOrNull() != null &&
        match.groupValues[3].toLongOrNull() != null
}

private fun JsonElement?.nonEmptyJsonString(): String? {
    val primitive = this as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

/**
 * Re-validates the additive `suggestedRuntimeVersions` field from `GET /api/servers/:id/machines`,
 * matching `@botiverse/oar/suggested-versions` `parseSuggestedVersions`:
 * - Drops malformed individual runtime rows while keeping valid siblings.
 * - Returns `null` when absent or when the root document is malformed (so callers fall back to the
 *   bundled OAR floor without failing the machine list load).
 */
@RaftCoreInternalApi fun parseSuggestedRuntimeVersions(raw: JsonElement?): SuggestedRuntimeVersionsManifest? {
    val root = raw as? JsonObject ?: return null
    val schemaPrimitive = root["schemaVersion"] as? JsonPrimitive ?: return null
    if (schemaPrimitive.isString || schemaPrimitive.doubleOrNull != 1.0) return null
    val updatedAt = root["updatedAt"].nonEmptyJsonString() ?: return null
    val runtimesObject = root["runtimes"] as? JsonObject ?: return null

    val entries = linkedMapOf<String, SuggestedRuntimeVersionEntry>()
    for ((rawKey, rawItem) in runtimesObject) {
        val runtimeId = rawKey.trim()
        if (runtimeId.isEmpty()) continue
        val item = rawItem as? JsonObject ?: continue
        val version = item["version"].nonEmptyJsonString() ?: continue
        if (!isValidSuggestedSemver(version)) continue
        val reason = item["reason"].nonEmptyJsonString() ?: continue
        entries[runtimeId] = SuggestedRuntimeVersionEntry(version = version, reason = reason)
    }
    return SuggestedRuntimeVersionsManifest(
        schemaVersion = 1,
        updatedAt = updatedAt,
        runtimes = entries.toMap(),
    )
}
