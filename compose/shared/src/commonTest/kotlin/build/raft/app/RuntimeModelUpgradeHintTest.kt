package build.raft.app

import build.raft.app.data.RuntimeOperationErrorCode
import build.raft.app.data.RuntimeUpgradeResult
import build.raft.app.data.RuntimeUpgradeUnsupportedReason
import build.raft.app.data.SuggestedRuntimeVersionEntry
import build.raft.app.data.SuggestedRuntimeVersionsManifest
import build.raft.app.data.parseSuggestedRuntimeVersions
import build.raft.app.data.runtimeform.v2.RuntimeFormV2SourceStatus
import build.raft.app.data.runtimeform.v2.RuntimeFormV2UnavailableChoice
import build.raft.app.resources.*
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure unit tests for `#wg-mobile-sync:#344` (`botiverse/slock` `#17086`, commit `0c6b52da`):
 * SemVer 2.0.0 extraction & comparison, OAR suggested-versions floor, unavailable model reason
 * classification, unified priority resolver, CJK-aware sentence/action joining, and upgrade
 * settlement/failure copy mapping.
 */
class RuntimeModelUpgradeHintTest {
    @Test
    fun extractAndCompareSemverFollowsSemver200IncludingPrereleaseAndRawCliStrings() {
        assertEquals("2.1.59", extractRuntimeSemver("2.1.59 (Claude Code)"))
        assertEquals("0.150.0", extractRuntimeSemver("codex-cli 0.150.0"))
        assertEquals("0.166.0-rc.1", extractRuntimeSemver("v0.166.0-rc.1"))
        assertNull(extractRuntimeSemver("unknown"))
        assertNull(extractRuntimeSemver(null))

        assertTrue(requireNotNull(compareRuntimeSemver("0.150.0", "0.166.0")) < 0)
        assertTrue(requireNotNull(compareRuntimeSemver("0.166.0-rc.1", "0.166.0")) < 0)
        assertTrue(requireNotNull(compareRuntimeSemver("0.166.0-beta.2", "0.166.0-beta.10")) < 0)
        assertTrue(requireNotNull(compareRuntimeSemver("0.166.0-1", "0.166.0-alpha")) < 0)
        assertEquals(0, compareRuntimeSemver("0.166.0", "0.166.0"))
        assertTrue(requireNotNull(compareRuntimeSemver("2.1.321", "2.1.200")) > 0)
        assertNull(compareRuntimeSemver("not-a-version", "1.0.0"))
    }

    @Test
    fun classifyUnavailableModelReasonDistinguishesUpgradeVersionGenericAndPlanGatedReasons() {
        assertEquals(
            UnavailableModelReasonDisplay.UpgradeVersion("2.1.321"),
            classifyUnavailableModelReason("Requires Claude Code 2.1.321+"),
        )
        assertEquals(
            UnavailableModelReasonDisplay.UpgradeVersion("0.166.0-beta.1"),
            classifyUnavailableModelReason("Needs v0.166.0-beta.1 or newer"),
        )
        assertEquals(
            UnavailableModelReasonDisplay.UpgradeGeneric,
            classifyUnavailableModelReason("Update Claude Code to use this model"),
        )
        assertEquals(
            UnavailableModelReasonDisplay.UpgradeGeneric,
            classifyUnavailableModelReason("需要升级 CLI 才能使用"),
        )
        assertEquals(
            UnavailableModelReasonDisplay.Raw("Requires Claude Max plan"),
            classifyUnavailableModelReason("Requires Claude Max plan"),
        )
        assertEquals(
            UnavailableModelReasonDisplay.Raw("Needs a paid plan"),
            classifyUnavailableModelReason("Needs a paid plan"),
        )
        assertNull(classifyUnavailableModelReason("   "))
        assertNull(classifyUnavailableModelReason(null))
    }

    @Test
    fun priorityResolverOrdersRuntimeOutdatedOverUnavailableModelsOverSuggestedVersion() {
        val upgradeGated =
            listOf(
                RuntimeFormV2UnavailableChoice("claude-opus-4-6", "Claude Opus 4.6", reason = "Requires Claude Code 2.1.321+"),
                RuntimeFormV2UnavailableChoice("claude-sonnet-4-6", "Claude Sonnet 4.6", reason = "Update Claude Code to use this model"),
                RuntimeFormV2UnavailableChoice("claude-max-only", "Claude Max", reason = "Requires Claude Max plan"),
                RuntimeFormV2UnavailableChoice("connection:c1", "Saved conn", reason = "Update required", connectionId = "c1"),
            )

        // Priority 1: runtime_outdated (non-stale) beats Layer 1 & Layer 2.
        val outdated =
            resolveModelUpgradeHint(
                runtimeId = "claude",
                installedVersion = "2.1.200",
                sourceStatus = RuntimeFormV2SourceStatus(reason = "runtime_outdated", unavailable = false, stale = false, retryable = true),
                unavailableOptions = upgradeGated,
            )
        assertEquals(RuntimeModelUpgradeHint.RuntimeOutdated, outdated)
        assertTrue(outdated!!.isDanger)

        // Non-outdated sourceStatus (probe_timeout, stale, not_signed_in) suppresses upgrade hint.
        assertNull(
            resolveModelUpgradeHint(
                runtimeId = "claude",
                installedVersion = "2.1.200",
                sourceStatus = RuntimeFormV2SourceStatus(reason = "probe_timeout", unavailable = false, stale = false, retryable = true),
                unavailableOptions = upgradeGated,
            )
        )
        assertNull(
            resolveModelUpgradeHint(
                runtimeId = "claude",
                installedVersion = "2.1.200",
                sourceStatus = RuntimeFormV2SourceStatus(reason = "runtime_outdated", unavailable = false, stale = true, retryable = true),
                unavailableOptions = upgradeGated,
            )
        )
        assertNull(
            resolveModelUpgradeHint(
                runtimeId = "claude",
                installedVersion = "2.1.200",
                sourceStatus = RuntimeFormV2SourceStatus(reason = "not_signed_in", unavailable = true, stale = false, retryable = false),
                unavailableOptions = upgradeGated,
            )
        )

        // Priority 2 (Layer 1): counts only non-connection upgrade-gated unavailable models (2 of 4).
        val layer1 =
            resolveModelUpgradeHint(
                runtimeId = "claude",
                installedVersion = "2.1.200",
                sourceStatus = null,
                unavailableOptions = upgradeGated,
            )
        assertEquals(RuntimeModelUpgradeHint.UnavailableModels(2), layer1)
        assertFalse(layer1!!.isDanger)

        // Priority 3 (Layer 2): plan-gated unavailable models do not trigger Layer 1 -> falls through to suggested_version.
        val planOnly = listOf(RuntimeFormV2UnavailableChoice("m1", "M1", reason = "Requires Max plan"))
        val layer2Codex =
            resolveModelUpgradeHint(
                runtimeId = "codex",
                installedVersion = "codex-cli 0.166.0",
                sourceStatus = null,
                unavailableOptions = planOnly,
            )
        assertEquals(RuntimeModelUpgradeHint.SuggestedVersion("0.166.0", "0.177.3"), layer2Codex)
        assertFalse(layer2Codex!!.isDanger)

        // Prerelease strictly below floor triggers Layer 2; at or above floor returns null.
        assertEquals(
            RuntimeModelUpgradeHint.SuggestedVersion("0.177.3-rc.1", "0.177.3"),
            resolveModelUpgradeHint("codex", "0.177.3-rc.1", null, emptyList()),
        )
        assertNull(resolveModelUpgradeHint("codex", "0.177.3", null, emptyList()))
        assertNull(resolveModelUpgradeHint("claude", "2.1.321 (Claude Code)", null, emptyList()))
        assertNull(resolveModelUpgradeHint("gemini", "1.0.0", null, emptyList()))
    }

    @Test
    fun servedSuggestedVersionsOverridesFloorOnlyWhenHigherOrEqualAndFallsBackToBundled() {
        val servedHigher =
            SuggestedRuntimeVersionsManifest(
                schemaVersion = 1,
                updatedAt = "2026-12-12",
                runtimes =
                    mapOf(
                        "codex" to SuggestedRuntimeVersionEntry(version = "0.180.0", reason = "Supports GPT-6.4"),
                        "gemini" to SuggestedRuntimeVersionEntry(version = "1.5.0", reason = "Supports Gemini next"),
                    ),
            )

        // Bundled: 0.177.3 is at the floor -> no hint.
        assertNull(resolveModelUpgradeHint("codex", "0.177.3", null, emptyList(), servedSuggestedVersions = null))

        // Served floor moved to 0.180.0 -> 0.177.3 now triggers Layer 2 with served version and reason.
        assertEquals(
            RuntimeModelUpgradeHint.SuggestedVersion("0.177.3", "0.180.0"),
            resolveModelUpgradeHint("codex", "0.177.3", null, emptyList(), servedSuggestedVersions = servedHigher),
        )
        assertEquals(
            "Supports GPT-6.4",
            suggestedVersionAdviceForRuntime("codex", "0.177.3", servedSuggestedVersions = servedHigher)?.reason,
        )

        // A runtime the served copy does not list keeps its bundled floor.
        assertEquals(
            RuntimeModelUpgradeHint.SuggestedVersion("2.1.200", "2.1.321"),
            resolveModelUpgradeHint("claude", "2.1.200", null, emptyList(), servedSuggestedVersions = servedHigher),
        )

        // A runtime newly listed by the served copy (absent from bundled) uses the served entry,
        // including Raft-to-OAR alias mapping (e.g. kimi-sdk -> kimi).
        val servedWithAlias =
            servedHigher.copy(
                runtimes =
                    servedHigher.runtimes +
                        ("kimi" to SuggestedRuntimeVersionEntry(version = "2.0.0", reason = "Supports Kimi next")),
            )
        assertEquals(
            RuntimeModelUpgradeHint.SuggestedVersion("1.2.0", "1.5.0"),
            resolveModelUpgradeHint("gemini", "1.2.0", null, emptyList(), servedSuggestedVersions = servedWithAlias),
        )
        assertEquals(
            RuntimeModelUpgradeHint.SuggestedVersion("1.9.0", "2.0.0"),
            resolveModelUpgradeHint("kimi-sdk", "1.9.0", null, emptyList(), servedSuggestedVersions = servedWithAlias),
        )

        // A served entry lower than (or a prerelease of) this build's bundled floor is ignored:
        // the higher bundled floor AND bundled reason win.
        val servedLower =
            SuggestedRuntimeVersionsManifest(
                schemaVersion = 1,
                updatedAt = "2026-12-10",
                runtimes =
                    mapOf(
                        "codex" to SuggestedRuntimeVersionEntry(version = "0.166.0", reason = "Old"),
                        "claude" to SuggestedRuntimeVersionEntry(version = "2.1.321-alpha.1", reason = "Prerelease"),
                    ),
            )
        val codexLowerAdvice =
            suggestedVersionAdviceForRuntime("codex", "0.160.0", servedSuggestedVersions = servedLower)
        assertEquals("0.177.3", codexLowerAdvice?.suggestedMinVersion)
        assertEquals(OAR_BUNDLED_SUGGESTED_VERSIONS.getValue("codex").reason, codexLowerAdvice?.reason)
        val claudeLowerAdvice =
            suggestedVersionAdviceForRuntime("claude", "2.1.200", servedSuggestedVersions = servedLower)
        assertEquals("2.1.321", claudeLowerAdvice?.suggestedMinVersion)
        assertEquals(OAR_BUNDLED_SUGGESTED_VERSIONS.getValue("claude").reason, claudeLowerAdvice?.reason)

        // Same version as bundled accepts the served reason.
        val servedSameVersion =
            SuggestedRuntimeVersionsManifest(
                schemaVersion = 1,
                updatedAt = "2026-12-12",
                runtimes =
                    mapOf("claude" to SuggestedRuntimeVersionEntry(version = "2.1.321", reason = "Updated note")),
            )
        assertEquals(
            "Updated note",
            suggestedVersionAdviceForRuntime("claude", "2.1.200", servedSuggestedVersions = servedSameVersion)?.reason,
        )

        // Malformed served payloads parse to null and fall back to the bundled floor.
        assertNull(parseSuggestedRuntimeVersions(Json.parseToJsonElement("""{"schemaVersion":99,"updatedAt":"2026-12-12","runtimes":{}}""")))
        assertNull(parseSuggestedRuntimeVersions(Json.parseToJsonElement("""{"schemaVersion":"1","updatedAt":"2026-12-12","runtimes":{}}""")))
        assertNull(parseSuggestedRuntimeVersions(Json.parseToJsonElement(""""not a manifest"""")))
        assertNull(
            resolveModelUpgradeHint(
                "codex",
                "0.177.3",
                null,
                emptyList(),
                servedSuggestedVersions = parseSuggestedRuntimeVersions(Json.parseToJsonElement("""{"schemaVersion":99,"runtimes":{}}""")),
            )
        )
    }

    @Test
    fun cjkSentenceJoinerAndInlineActionGapRespectPunctuation() {
        assertEquals("Sentence one. Sentence two.", joinLocalizedSentences("Sentence one.", "Sentence two."))
        assertEquals("Codex CLI 版本较旧，可能缺少新模型。Computer 的所有者可以升级。", joinLocalizedSentences("Codex CLI 版本较旧，可能缺少新模型。", "Computer 的所有者可以升级。"))
        assertEquals(" ", inlineActionGap("Sentence one."))
        assertEquals("", inlineActionGap("Codex CLI 版本较旧，可能缺少新模型。"))
        assertEquals("", inlineActionGap("升级没有完成："))
    }

    @Test
    fun upgradeSuccessAndFailureCopyMapAllRefusalsAndDoneResults() {
        assertTrue(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Upgraded("2.1.200", "2.1.321"))))
        assertTrue(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Current("2.1.321"))))
        assertFalse(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Idle))
        assertFalse(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Running))
        assertFalse(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Failed(1))))
        assertFalse(isRuntimeUpgradeSuccess(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Broken(null))))

        assertNull(runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Idle))
        assertNull(runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Running))
        assertNull(runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Upgraded())))
        assertNull(runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Current())))

        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_offline, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Refused(ComputerRuntimeOperationRefusal.ComputerOffline)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_timeout, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Refused(ComputerRuntimeOperationRefusal.ComputerTimeout)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_rate_limited, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Refused(ComputerRuntimeOperationRefusal.RateLimited)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_computer_too_old, retryable = false),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Refused(ComputerRuntimeOperationRefusal.ComputerUpgradeRequired)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Refused(ComputerRuntimeOperationRefusal.Failed)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_unchanged, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Unchanged("2.1.200"))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Failed(1))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(
                Res.string.runtime_form_v2_upgrade_hint_failed_broken,
                retryable = false,
                includesRuntimeName = true,
            ),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Broken(null))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_requires_terminal, retryable = false),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Unsupported(RuntimeUpgradeUnsupportedReason.RequiresTerminal))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_unsupported_installation, retryable = false),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Unsupported(RuntimeUpgradeUnsupportedReason.UnsupportedInstallation))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_not_installed, retryable = false),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.NotInstalled)),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed_in_progress, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Error(RuntimeOperationErrorCode.InProgress))),
        )
        assertEquals(
            RuntimeModelUpgradeFailureCopy(Res.string.runtime_form_v2_upgrade_hint_failed, retryable = true),
            runtimeModelUpgradeFailureCopy(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Error(RuntimeOperationErrorCode.Internal))),
        )
    }
}
