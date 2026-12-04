package build.raft.app

import build.raft.app.data.ComputerReadinessBehaviour
import build.raft.app.data.ComputerReadinessFact
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.parseComputerReadinessFact
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.isComputerFeatureTooOldAdvisory
import build.raft.app.model.isComputerFeatureTooOldBlocked
import build.raft.app.resources.Res
import build.raft.app.resources.agent_readiness_computer_feature_too_old_title
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ComputerFeatureUpgradeStateTest {

    private val englishCopy =
        object : ComputerFeatureTooOldCopy {
            override val thisComputer: String = "this Computer"
            override fun blockedLeadWithMinAndCurrent(model: String, min: String, computer: String, current: String): String =
                "$model needs Raft Computer v$min or later; $computer has v$current."
            override fun blockedLeadWithMin(model: String, min: String): String =
                "$model needs Raft Computer v$min or later."
            override fun blockedLeadNewerWithCurrent(model: String, computer: String, current: String): String =
                "$model needs a newer Raft Computer; $computer has v$current."
            override fun blockedLeadNewer(model: String): String =
                "$model needs a newer Raft Computer."
            override fun blockedActionDefault(computer: String): String =
                "Upgrade $computer or pick another model."
            override val blockedActionPickAnother: String = "Pick another model."
            override val messagesKept: String = "Messages are kept and will be delivered."
            override fun advisoryAntigravityWithCurrent(runtime: String, computer: String, min: String, current: String): String =
                "$runtime on $computer is using its default model, not the one you picked: picking a model needs Raft Computer v$min or later; it has v$current."
            override fun advisoryAntigravity(runtime: String, computer: String, min: String): String =
                "$runtime on $computer is using its default model, not the one you picked: picking a model needs Raft Computer v$min or later."
            override fun advisorySessionKeepsGoing(computer: String): String =
                "This session keeps going; once it ends, the agent won't start again until $computer is upgraded."
            override fun endingDesktop(computer: String): String =
                "Update Raft Desktop on $computer."
            override fun endingNoControl(owner: String, computer: String): String =
                "Ask $owner, who owns $computer, to upgrade it."
            override fun endingNoControlUnknownOwner(computer: String): String =
                "Ask the owner of $computer to upgrade it."
            override val endingTargetBelowMin: String = "No Raft Computer update supports this yet."
            override fun endingOpenComputer(link: String): String = "See how to upgrade it on $link."
            override fun computerPageLink(computer: String): String = "$computer's page"
            override fun pickerAdvisoryWithCurrent(min: String, computer: String, current: String, runtime: String): String =
                "Picking a model needs Raft Computer v$min or later; $computer has v$current. Until it's upgraded, $runtime uses its default model."
            override fun pickerAdvisory(min: String, runtime: String): String =
                "Picking a model needs Raft Computer v$min or later. Until it's upgraded, $runtime uses its default model."
            override fun pickerBlockedWithMinAndCurrent(model: String, min: String, computer: String, current: String): String =
                "$model needs Raft Computer v$min or later; $computer has v$current. The agent won't start on it until it's upgraded."
            override fun pickerBlockedWithMin(model: String, min: String): String =
                "$model needs Raft Computer v$min or later. The agent won't start on it until it's upgraded."
            override fun pickerBlockedNewerWithCurrent(model: String, computer: String, current: String): String =
                "$model needs a newer Raft Computer; $computer has v$current. The agent won't start on it until it's upgraded."
            override fun pickerBlockedNewer(model: String): String =
                "$model needs a newer Raft Computer. The agent won't start on it until it's upgraded."
        }

    @Test
    fun resolveUpgradeActionChecksTargetBelowMinBeforeNoControl() {
        // Non-controller must still see TargetBelowMin when the published release doesn't reach minVersion
        assertEquals(
            ComputerFeatureUpgradeResolution.TargetBelowMin,
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.OneClick("1.25.7"),
                machineRowLoaded = true,
                machineOnline = true,
                canControl = false,
                minVersion = "1.25.8",
                currentVersion = "1.25.6",
                ownerName = "Alice",
            ),
        )
        assertEquals(
            ComputerFeatureUpgradeResolution.TargetBelowMin,
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.UpToDate,
                machineRowLoaded = true,
                machineOnline = true,
                canControl = false,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
                ownerName = "Alice",
            ),
        )
    }

    @Test
    fun resolveUpgradeActionCoversEveryCardAndPermissionBranch() {
        // Pre-load hold
        assertEquals(
            ComputerFeatureUpgradeResolution.Reading,
            resolveComputerFeatureUpgradeAction(
                cardState = null,
                machineRowLoaded = false,
                machineOnline = false,
                canControl = true,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
            ),
        )
        // Loaded but cardState Reading (unknown version) must NOT stay stuck in Reading
        assertEquals(
            ComputerFeatureUpgradeResolution.ManagedByDesktop,
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.Reading,
                machineRowLoaded = true,
                machineOnline = true,
                canControl = true,
                minVersion = "1.25.8",
                currentVersion = null,
                managedByDesktopHint = true,
            ),
        )
        // One-click + online + control + target >= min -> OneClick
        val oneClick =
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.OneClick("1.25.8"),
                machineRowLoaded = true,
                machineOnline = true,
                canControl = true,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
            )
        assertEquals(ComputerFeatureUpgradeResolution.OneClick("1.25.8"), oneClick)
        assertTrue(resolutionShowsUpgradeButton(oneClick))

        // One-click + offline -> OpenComputer
        assertEquals(
            ComputerFeatureUpgradeResolution.OpenComputer,
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.OneClick("1.25.8"),
                machineRowLoaded = true,
                machineOnline = false,
                canControl = true,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
            ),
        )

        // Upgrading -> Upgrading
        val upgrading =
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.Upgrading("1.26.0"),
                machineRowLoaded = true,
                machineOnline = true,
                canControl = true,
                minVersion = null,
                currentVersion = "1.25.8",
            )
        assertEquals(ComputerFeatureUpgradeResolution.Upgrading("1.26.0"), upgrading)
        assertTrue(resolutionShowsUpgradeButton(upgrading))

        // No control when upgrade IS sufficient -> NoControl
        val noControl =
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.OneClick("1.25.8"),
                machineRowLoaded = true,
                machineOnline = true,
                canControl = false,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
                ownerName = "Alice",
            )
        assertEquals(ComputerFeatureUpgradeResolution.NoControl("Alice"), noControl)
        assertFalse(resolutionShowsUpgradeButton(noControl))

        // ManagedByDesktop card state
        assertEquals(
            ComputerFeatureUpgradeResolution.ManagedByDesktop,
            resolveComputerFeatureUpgradeAction(
                cardState = RaftComputerCardState.ManagedByDesktop,
                machineRowLoaded = true,
                machineOnline = true,
                canControl = true,
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
            ),
        )
    }

    @Test
    fun formatDetailMatchesBlockedAndAdvisoryCopyRules() {
        val blockedParams =
            ComputerFeatureTooOldParams(
                featureKind = ComputerFeatureTooOldKind.BuiltinCatalogModel,
                runtime = "builtin",
                model = "minimax/MiniMax-M4",
                minVersion = null,
                currentVersion = "1.25.8",
                managedByDesktop = false,
            )
        assertEquals(
            "minimax/MiniMax-M4 needs a newer Raft Computer; Studio has v1.25.8. Upgrade Studio or pick another model. Messages are kept and will be delivered.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Blocked,
                params = blockedParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.OneClick("1.26.0"),
            ),
        )
        assertEquals(
            "minimax/MiniMax-M4 needs a newer Raft Computer; Studio has v1.25.8. No Raft Computer update supports this yet. Pick another model. Messages are kept and will be delivered.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Blocked,
                params = blockedParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.TargetBelowMin,
            ),
        )
        assertEquals(
            "minimax/MiniMax-M4 needs a newer Raft Computer; Studio has v1.25.8. Ask Alice, who owns Studio, to upgrade it. Messages are kept and will be delivered.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Blocked,
                params = blockedParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.NoControl("Alice"),
            ),
        )

        val advisoryAgParams =
            ComputerFeatureTooOldParams(
                featureKind = ComputerFeatureTooOldKind.AntigravityModelSelection,
                runtime = "antigravity",
                model = "gemini-2.5-pro",
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
                managedByDesktop = false,
            )
        assertEquals(
            "Antigravity on Studio is using its default model, not the one you picked: picking a model needs Raft Computer v1.25.8 or later; it has v1.25.7. See how to upgrade it on Studio's page.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Advisory,
                params = advisoryAgParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.OpenComputer,
                omitOpenComputerEnding = false,
                runtimeDisplayName = { "Antigravity" },
            ),
        )
        // Interactive link mode omits plain ending so caller appends clickable TextLink
        assertEquals(
            "Antigravity on Studio is using its default model, not the one you picked: picking a model needs Raft Computer v1.25.8 or later; it has v1.25.7.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Advisory,
                params = advisoryAgParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.OpenComputer,
                omitOpenComputerEnding = true,
                runtimeDisplayName = { "Antigravity" },
            ),
        )
        // Live warm Built-in advisory session copy
        assertEquals(
            "minimax/MiniMax-M4 needs a newer Raft Computer; Studio has v1.25.8. This session keeps going; once it ends, the agent won't start again until Studio is upgraded.",
            formatComputerFeatureTooOldDetail(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Advisory,
                params = blockedParams,
                computerName = "Studio",
                resolution = ComputerFeatureUpgradeResolution.OneClick("1.26.0"),
            ),
        )
    }

    @Test
    fun formatPickerSentenceAndWireParsingRoundTrip() {
        assertEquals(
            "Picking a model needs Raft Computer v1.25.8 or later; Air has v1.25.7. Until it's upgraded, Antigravity uses its default model. Update Raft Desktop on Air.",
            formatComputerFeaturePickerSentence(
                copy = englishCopy,
                behaviour = ComputerFeatureTooOldBehaviour.Advisory,
                runtime = "antigravity",
                model = "gemini-2.5-pro",
                minVersion = "1.25.8",
                currentVersion = "1.25.7",
                computerName = "Air",
                resolution = ComputerFeatureUpgradeResolution.ManagedByDesktop,
                runtimeDisplayName = { "Antigravity" },
            ),
        )

        val factJson =
            Json.parseToJsonElement(
                """
                {
                  "resource": {"kind": "model", "key": "shared:builtin", "model": "minimax/MiniMax-M4"},
                  "code": "computer_feature_too_old",
                  "behaviour": "blocked",
                  "since": 1733320000000,
                  "params": {
                    "featureKind": "builtin_catalog_model",
                    "runtime": "builtin",
                    "model": "minimax/MiniMax-M4",
                    "currentVersion": "1.25.8",
                    "managedByDesktop": true
                  }
                }
                """.trimIndent(),
            )
        val parsed = assertNotNull(parseComputerReadinessFact(factJson))
        assertEquals(COMPUTER_FEATURE_TOO_OLD_CODE, parsed.code)
        assertEquals(ComputerReadinessBehaviour.Blocked, parsed.behaviour)
        val parsedParams = parseComputerFeatureTooOldParams(parsed)
        assertEquals(ComputerFeatureTooOldKind.BuiltinCatalogModel, parsedParams.featureKind)
        assertEquals("builtin", parsedParams.runtime)
        assertEquals("minimax/MiniMax-M4", parsedParams.model)
        assertEquals("1.25.8", parsedParams.currentVersion)
        assertTrue(parsedParams.managedByDesktop)

        val agentReadinessBlocked =
            AgentReadiness(
                state = "blocked",
                primary =
                    AgentReadinessFact(
                        code = COMPUTER_FEATURE_TOO_OLD_CODE,
                        behaviour = "blocked",
                        featureKind = "builtin_catalog_model",
                        runtime = "builtin",
                        model = "minimax/MiniMax-M4",
                        currentVersion = "1.25.8",
                    ),
            )
        assertTrue(agentReadinessBlocked.isComputerFeatureTooOldBlocked())
        assertFalse(agentReadinessBlocked.isComputerFeatureTooOldAdvisory())
        val spec = resolveAgentReadinessCopySpec(agentReadinessBlocked, "builtin", 1733320001000L)
        assertEquals(Res.string.agent_readiness_computer_feature_too_old_title, spec.title.res)
        assertEquals(COMPUTER_FEATURE_TOO_OLD_CODE, spec.code)

        val agentReadinessAdvisory =
            AgentReadiness(
                state = "advisory",
                primary =
                    AgentReadinessFact(
                        code = COMPUTER_FEATURE_TOO_OLD_CODE,
                        behaviour = "advisory",
                        featureKind = "antigravity_model_selection",
                        runtime = "antigravity",
                        minVersion = "1.25.8",
                        currentVersion = "1.25.7",
                    ),
            )
        assertFalse(agentReadinessAdvisory.isComputerFeatureTooOldBlocked())
        assertTrue(agentReadinessAdvisory.isComputerFeatureTooOldAdvisory())
    }
}
