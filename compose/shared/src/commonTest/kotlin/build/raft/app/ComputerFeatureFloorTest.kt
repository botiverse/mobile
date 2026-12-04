package build.raft.app

import build.raft.app.data.runtimeform.v2.RuntimeFormV2Choice
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Source
import build.raft.app.data.runtimeform.v2.RuntimeFormV2SourceKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ComputerFeatureFloorTest {

    @Test
    fun normalizeComputerReleaseVersionStripsPrereleaseAndBuild() {
        assertEquals("1.25.8", raftNormalizeComputerReleaseVersion("1.25.8"))
        assertEquals("1.25.8", raftNormalizeComputerReleaseVersion("1.25.8-rc.1"))
        assertEquals("1.25.8", raftNormalizeComputerReleaseVersion("1.25.8+build.42"))
        assertEquals("1.25.8", raftNormalizeComputerReleaseVersion("  1.25.8-beta.2+sha.abc  "))
        assertNull(raftNormalizeComputerReleaseVersion(null))
        assertNull(raftNormalizeComputerReleaseVersion("   "))
        assertNull(raftNormalizeComputerReleaseVersion("v1.25.8"))
        assertNull(raftNormalizeComputerReleaseVersion("dev"))
    }

    @Test
    fun computerVersionBelowMinComparesReleaseCore() {
        assertTrue(computerVersionBelowMin("1.25.7", "1.25.8"))
        assertTrue(computerVersionBelowMin("1.25.7-rc.1", "1.25.8"))
        assertFalse(computerVersionBelowMin("1.25.8", "1.25.8"))
        assertFalse(computerVersionBelowMin("1.25.8-rc.1", "1.25.8"))
        assertFalse(computerVersionBelowMin("1.26.0", "1.25.8"))
        assertFalse(computerVersionBelowMin(null, "1.25.8"))
        assertFalse(computerVersionBelowMin("not-semver", "1.25.8"))
    }

    @Test
    fun computerUpgradeTargetReachesMinChecksStaticAndDynamicFloors() {
        assertTrue(computerUpgradeTargetReachesMin("1.25.8", "1.25.8", "1.25.7"))
        assertTrue(computerUpgradeTargetReachesMin("1.25.8-rc.1", "1.25.8", "1.25.7"))
        assertTrue(computerUpgradeTargetReachesMin("1.26.0", "1.25.8", "1.25.7"))
        assertFalse(computerUpgradeTargetReachesMin("1.25.7", "1.25.8", "1.25.6"))
        assertFalse(computerUpgradeTargetReachesMin("invalid", "1.25.8", "1.25.6"))
        assertFalse(computerUpgradeTargetReachesMin(null, "1.25.8", "1.25.6"))

        // Dynamic Built-in catalog mismatch (minVersion == null): requires target > current when current is valid SemVer
        assertTrue(computerUpgradeTargetReachesMin("1.26.0", null, "1.25.8"))
        assertFalse(computerUpgradeTargetReachesMin("1.25.8", null, "1.25.8"))
        assertFalse(computerUpgradeTargetReachesMin("1.25.7", null, "1.25.8"))
        assertTrue(computerUpgradeTargetReachesMin("1.26.0", null, null))
    }

    @Test
    fun staticAntigravityFloorTriggersOnlyForExplicitModelsBelowFloor() {
        val gap = staticComputerFeatureRequirementForAgent("antigravity", "gemini-2.5-pro", "1.25.7")
        assertNotNull(gap)
        assertEquals(ComputerFeatureTooOldKind.AntigravityModelSelection, gap.featureKind)
        assertEquals("antigravity", gap.runtime)
        assertEquals("gemini-2.5-pro", gap.model)
        assertEquals(ANTIGRAVITY_MODEL_SELECTION_MIN_VERSION, gap.minVersion)
        assertEquals("1.25.7", gap.currentVersion)
        assertEquals("1.25.8", staticComputerModelOptionMinVersion("antigravity", "gemini-2.5-pro", "1.25.7"))

        // Default / auto / blank stay exempt
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "default", "1.25.7"))
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "AUTO", "1.25.7"))
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "", "1.25.7"))
        // At or above floor -> satisfied
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "gemini-2.5-pro", "1.25.8"))
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "gemini-2.5-pro", "1.26.0"))
        // Unknown version -> fail-open (no false warning)
        assertNull(staticComputerFeatureRequirementForAgent("antigravity", "gemini-2.5-pro", null))
        // Non-antigravity runtime -> no static floor
        assertNull(staticComputerFeatureRequirementForAgent("claude", "claude-sonnet-4-6", "1.25.7"))
    }

    @Test
    fun resolveModelPickerGapHandlesAntigravityAdvisoryAndBuiltinEditingBlocked() {
        val agGap =
            resolveModelPickerComputerFeatureGap(
                fieldKey = "model",
                runtimeId = "antigravity",
                currentModel = "gemini-2.5-pro",
                computerVersion = "1.25.7",
                editing = false,
                providerId = null,
                source = null,
                listedChoices = emptyList(),
            )
        assertNotNull(agGap)
        assertEquals(ComputerFeatureTooOldBehaviour.Advisory, agGap.behaviour)
        assertEquals("1.25.8", agGap.minVersion)
        assertEquals("1.25.7", agGap.currentVersion)

        val liveBuiltinSource =
            RuntimeFormV2Source(
                sourceId = "builtin_models",
                kind = RuntimeFormV2SourceKind.DependentSelect,
                pointer = "/model",
                status = "live",
                optionsByValue = mapOf("minimax" to listOf(RuntimeFormV2Choice("minimax/MiniMax-M3", "MiniMax-M3"))),
            )
        // Server-listed Pi 1.8.0 model absent from older Computer's live catalog -> Blocked on edit
        assertEquals("minimax/MiniMax-M4", serverListedBuiltInModelId("minimax", "MiniMax-M4"))
        assertEquals("minimax/MiniMax-M4", serverListedBuiltInModelId(null, "minimax/MiniMax-M4"))

        val builtinBlocked =
            resolveModelPickerComputerFeatureGap(
                fieldKey = "model",
                runtimeId = "builtin",
                currentModel = "minimax/MiniMax-M4",
                computerVersion = "1.25.8",
                editing = true,
                providerId = "minimax",
                source = liveBuiltinSource,
                listedChoices = listOf(RuntimeFormV2Choice("minimax/MiniMax-M3", "MiniMax-M3")),
            )
        assertNotNull(builtinBlocked)
        assertEquals(ComputerFeatureTooOldBehaviour.Blocked, builtinBlocked.behaviour)
        assertEquals("minimax/MiniMax-M4", builtinBlocked.model)
        assertNull(builtinBlocked.minVersion)
        assertEquals("1.25.8", builtinBlocked.currentVersion)

        // Not shown on create (editing = false)
        assertNull(
            resolveModelPickerComputerFeatureGap(
                fieldKey = "model",
                runtimeId = "builtin",
                currentModel = "minimax/MiniMax-M4",
                computerVersion = "1.25.8",
                editing = false,
                providerId = "minimax",
                source = liveBuiltinSource,
                listedChoices = listOf(RuntimeFormV2Choice("minimax/MiniMax-M3", "MiniMax-M3")),
            )
        )

        // Not shown when source is fallback (not live)
        assertNull(
            resolveModelPickerComputerFeatureGap(
                fieldKey = "model",
                runtimeId = "builtin",
                currentModel = "minimax/MiniMax-M4",
                computerVersion = "1.25.8",
                editing = true,
                providerId = "minimax",
                source = liveBuiltinSource.copy(status = "fallback"),
                listedChoices = listOf(RuntimeFormV2Choice("minimax/MiniMax-M3", "MiniMax-M3")),
            )
        )

        // Not shown when model IS in the Computer's live choices
        assertNull(
            resolveModelPickerComputerFeatureGap(
                fieldKey = "model",
                runtimeId = "builtin",
                currentModel = "minimax/MiniMax-M4",
                computerVersion = "1.25.8",
                editing = true,
                providerId = "minimax",
                source = liveBuiltinSource,
                listedChoices = listOf(RuntimeFormV2Choice("minimax/MiniMax-M4", "MiniMax-M4")),
            )
        )
    }
}
