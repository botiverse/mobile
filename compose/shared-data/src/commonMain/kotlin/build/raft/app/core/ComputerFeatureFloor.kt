package build.raft.app

/*
 * Static Computer feature-version floors (`slock#18264`, `packages/shared/src/computerFeatureFloor.ts`).
 *
 * Only shipped floors live here (never speculative future ones):
 * - `antigravity_model_selection`: `runtime = "antigravity"`, `minVersion = "1.25.8"`, applies when
 *   a non-default explicit model is selected (not blank, not "default", not "auto").
 */

@RaftCoreInternalApi const val COMPUTER_FEATURE_TOO_OLD_CODE: String = "computer_feature_too_old"

@RaftCoreInternalApi const val ANTIGRAVITY_MODEL_SELECTION_MIN_VERSION: String = "1.25.8"

@RaftCoreInternalApi enum class ComputerFeatureTooOldKind(val wire: String) {
    AntigravityModelSelection("antigravity_model_selection"),
    BuiltinCatalogModel("builtin_catalog_model");

    companion object {
        fun fromWire(raw: String?): ComputerFeatureTooOldKind? =
            entries.firstOrNull { it.wire == raw?.trim() }
    }
}

@RaftCoreInternalApi data class StaticComputerFeatureGap(
    val featureKind: ComputerFeatureTooOldKind,
    val runtime: String,
    val model: String,
    val minVersion: String,
    val currentVersion: String,
)

/**
 * Normalizes a Computer SemVer string to its `major.minor.patch` release core (strips `+build` and
 * `-prerelease`, so `1.25.8-rc.1` -> `"1.25.8"`). Returns null for blank or non-SemVer input.
 */
@RaftCoreInternalApi fun raftNormalizeComputerReleaseVersion(value: String?): String? {
    val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!raftIsComputerSemver(trimmed)) return null
    return trimmed.substringBefore('+').substringBefore('-')
}

/** True when [currentVersion] is a valid SemVer whose release core is strictly below [minVersion]. */
@RaftCoreInternalApi fun computerVersionBelowMin(currentVersion: String?, minVersion: String): Boolean {
    val currentCore = raftNormalizeComputerReleaseVersion(currentVersion) ?: return false
    val minCore = raftNormalizeComputerReleaseVersion(minVersion) ?: return false
    return raftCompareComputerVersions(currentCore, minCore) < 0
}

/**
 * True when upgrading a Computer to [targetVersion] is enough to satisfy a `computer_feature_too_old`
 * requirement (mirrors `computerUpgradeTargetReachesMin` in `computerFeatureFloor.ts`):
 * - [targetVersion] must be valid SemVer.
 * - If [minVersion] is a valid SemVer, require `targetCore >= minCore`.
 * - Otherwise (dynamic Built-in catalog mismatch with no static floor), if [currentVersion] is
 *   valid SemVer, require `compareComputerVersions(targetRaw, currentRaw) > 0`; if unknown, true.
 */
@RaftCoreInternalApi fun computerUpgradeTargetReachesMin(
    targetVersion: String?,
    minVersion: String?,
    currentVersion: String?,
): Boolean {
    val targetRaw = targetVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val targetCore = raftNormalizeComputerReleaseVersion(targetRaw) ?: return false
    val minCore = raftNormalizeComputerReleaseVersion(minVersion)
    if (minCore != null) {
        return raftCompareComputerVersions(targetCore, minCore) >= 0
    }
    val currentRaw = currentVersion?.trim()?.takeIf { it.isNotEmpty() }
    if (currentRaw != null && raftIsComputerSemver(currentRaw)) {
        return raftCompareComputerVersions(targetRaw, currentRaw) > 0
    }
    return true
}

private fun String?.isExplicitAntigravityModel(): Boolean {
    val trimmed = this?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return !trimmed.equals("default", ignoreCase = true) && !trimmed.equals("auto", ignoreCase = true)
}

/**
 * Returns the static Computer feature gap for an agent's `(runtime, model)` on [computerVersion],
 * or null when satisfied / unknown version / not covered by a static floor.
 */
@RaftCoreInternalApi fun staticComputerFeatureRequirementForAgent(
    runtime: String?,
    model: String?,
    computerVersion: String?,
): StaticComputerFeatureGap? {
    val normalizedRuntime = runtime?.trim()?.lowercase() ?: return null
    if (normalizedRuntime != "antigravity") return null
    if (!model.isExplicitAntigravityModel()) return null
    val currentCore = raftNormalizeComputerReleaseVersion(computerVersion) ?: return null
    if (!computerVersionBelowMin(currentCore, ANTIGRAVITY_MODEL_SELECTION_MIN_VERSION)) return null
    return StaticComputerFeatureGap(
        featureKind = ComputerFeatureTooOldKind.AntigravityModelSelection,
        runtime = "antigravity",
        model = model!!.trim(),
        minVersion = ANTIGRAVITY_MODEL_SELECTION_MIN_VERSION,
        currentVersion = currentCore,
    )
}

/**
 * Returns the minimum Computer version (`"1.25.8"`) to display beside a model picker option when
 * [computerVersion] is below that floor, or null when satisfied or unknown.
 */
@RaftCoreInternalApi fun staticComputerModelOptionMinVersion(
    runtime: String?,
    modelOptionValue: String?,
    computerVersion: String?,
): String? =
    staticComputerFeatureRequirementForAgent(
        runtime = runtime,
        model = modelOptionValue,
        computerVersion = computerVersion,
    )?.minVersion
