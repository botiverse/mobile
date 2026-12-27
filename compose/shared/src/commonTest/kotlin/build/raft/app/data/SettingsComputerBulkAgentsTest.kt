package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract parity tests for botiverse/slock #16692 (`runtimeConfig.codexAccess` parsing and
 * preservation across Computer bulk model changes, web `bulkChangeModelPlan.ts` +
 * `bulkChangeModelTier.test.ts`).
 */
class SettingsComputerBulkAgentsTest {
    @Test
    fun codexAccessPrimitivesMatchSlock16692() {
        assertEquals(setOf("auto", "inherit"), RAFT_CODEX_ACCESS_VALUES)
        assertTrue(isRaftCodexAccess("auto"))
        assertTrue(isRaftCodexAccess("inherit"))
        for (bad in listOf(null, "", "full", "danger-full-access", "AUTO")) {
            assertFalse(isRaftCodexAccess(bad), "expected invalid codexAccess: $bad")
        }

        assertEquals("auto", raftRuntimeConfigCodexAccess(SettingsComputerAgentRuntimeConfig(runtime = "codex", codexAccess = "auto")))
        assertEquals("inherit", raftRuntimeConfigCodexAccess(SettingsComputerAgentRuntimeConfig(runtime = "codex", codexAccess = "inherit")))
        assertNull(raftRuntimeConfigCodexAccess(SettingsComputerAgentRuntimeConfig(runtime = "codex", codexAccess = null)))
        assertNull(raftRuntimeConfigCodexAccess(SettingsComputerAgentRuntimeConfig(runtime = "codex", codexAccess = "full")))
        assertNull(raftRuntimeConfigCodexAccess(SettingsComputerAgentRuntimeConfig(runtime = "claude", codexAccess = "auto")))
        assertNull(raftRuntimeConfigCodexAccess(null))
    }

    @Test
    fun parseSharedSettingsComputerAgentsHydratesValidCodexAccessAndDropsInvalidOrNonCodex() {
        val body =
            """
            [
              {
                "id": "a-auto",
                "name": "AutoCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "fast" },
                  "codexAccess": "auto"
                }
              },
              {
                "id": "a-inherit",
                "name": "InheritCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "default" },
                  "codexAccess": "inherit"
                }
              },
              {
                "id": "a-all-access",
                "name": "FullCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "default" }
                }
              },
              {
                "id": "a-null",
                "name": "NullCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "default" },
                  "codexAccess": null
                }
              },
              {
                "id": "a-bad-string",
                "name": "BadStringCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "default" },
                  "codexAccess": "full"
                }
              },
              {
                "id": "a-bad-type",
                "name": "BadTypeCodex",
                "machineId": "m-1",
                "runtime": "codex",
                "model": "gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "codex",
                  "model": { "kind": "preset", "id": "gpt-5.5" },
                  "mode": { "kind": "default" },
                  "codexAccess": true
                }
              },
              {
                "id": "a-claude",
                "name": "ClaudeAgent",
                "machineId": "m-1",
                "runtime": "claude",
                "model": "sonnet",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "claude",
                  "provider": { "kind": "default" },
                  "model": { "kind": "preset", "id": "sonnet" },
                  "mode": { "kind": "default" },
                  "codexAccess": "auto"
                }
              }
            ]
            """.trimIndent()

        val parsed = requireNotNull(parseSharedSettingsComputerAgents(body, machineId = "m-1")).associateBy { it.id }
        assertEquals("auto", parsed.getValue("a-auto").runtimeConfig?.codexAccess)
        assertTrue(raftBulkAgentHasOnlyRebuildableSettings(parsed.getValue("a-auto")))
        assertEquals("inherit", parsed.getValue("a-inherit").runtimeConfig?.codexAccess)
        assertTrue(raftBulkAgentHasOnlyRebuildableSettings(parsed.getValue("a-inherit")))
        assertNull(parsed.getValue("a-all-access").runtimeConfig?.codexAccess)
        assertNull(parsed.getValue("a-null").runtimeConfig?.codexAccess)
        assertNull(parsed.getValue("a-bad-string").runtimeConfig?.codexAccess)
        assertNull(parsed.getValue("a-bad-type").runtimeConfig?.codexAccess)
        assertNull(parsed.getValue("a-claude").runtimeConfig?.codexAccess)
    }

    @Test
    fun bulkModelChangePreservesCodexAccessOnCodexAndOmitsWhenLeavingCodexOrAbsent() {
        fun codexAgent(codexAccess: String?, fastMode: Boolean = false, envVars: Map<String, String>? = null) =
            SettingsComputerAgentSnapshot(
                id = "agent-1",
                name = "Codex",
                runtime = "codex",
                model = "gpt-5.5",
                runtimeConfig =
                    SettingsComputerAgentRuntimeConfig(
                        runtime = "codex",
                        modelKind = "preset",
                        fastMode = fastMode,
                        envVars = envVars,
                        codexAccess = codexAccess,
                    ),
            )

        fun runtimeConfigOf(body: String) =
            Json.parseToJsonElement(body).jsonObject.getValue("runtimeConfig").jsonObject

        // Codex -> Codex preserves "auto" alongside fast mode and envVars.
        val autoStay =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = codexAgent(codexAccess = "auto", fastMode = true, envVars = mapOf("FOO" to "bar")),
                    target = RaftBulkModelTarget(runtime = "codex", model = "gpt-6.1-sol", reasoningEffort = "high"),
                    restart = false,
                )
            )
        assertEquals("auto", autoStay["codexAccess"]?.jsonPrimitive?.content)
        assertEquals("fast", autoStay["mode"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
        assertEquals("bar", autoStay["envVars"]?.jsonObject?.get("FOO")?.jsonPrimitive?.content)

        // Codex -> Codex preserves "inherit".
        val inheritStay =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = codexAgent(codexAccess = "inherit"),
                    target = RaftBulkModelTarget(runtime = "codex", model = "gpt-6.1-sol", reasoningEffort = null),
                    restart = false,
                )
            )
        assertEquals("inherit", inheritStay["codexAccess"]?.jsonPrimitive?.content)

        // Codex -> Claude drops codexAccess completely (key omitted, never null).
        val switchOffCodex =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = codexAgent(codexAccess = "auto"),
                    target = RaftBulkModelTarget(runtime = "claude", model = "sonnet", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("codexAccess" in switchOffCodex, "non-Codex runtimeConfig must omit codexAccess: $switchOffCodex")

        // Codex with All Access (absent) -> Codex omits codexAccess completely.
        val allAccessStay =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = codexAgent(codexAccess = null),
                    target = RaftBulkModelTarget(runtime = "codex", model = "gpt-6.1-sol", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("codexAccess" in allAccessStay, "All Access must store no codexAccess key: $allAccessStay")

        // Codex with invalid in-memory value ("full") -> Codex omits codexAccess.
        val invalidAccess =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = codexAgent(codexAccess = "full"),
                    target = RaftBulkModelTarget(runtime = "codex", model = "gpt-6.1-sol", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("codexAccess" in invalidAccess, "invalid codexAccess must not be emitted: $invalidAccess")

        // Non-Codex -> Codex does not carry over any stray codexAccess.
        val claudeToCodex =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent =
                        SettingsComputerAgentSnapshot(
                            id = "agent-2",
                            name = "Claude",
                            runtime = "claude",
                            model = "sonnet",
                            runtimeConfig =
                                SettingsComputerAgentRuntimeConfig(
                                    runtime = "claude",
                                    modelKind = "preset",
                                    providerKind = "default",
                                    codexAccess = "auto",
                                ),
                        ),
                    target = RaftBulkModelTarget(runtime = "codex", model = "gpt-6.1-sol", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("codexAccess" in claudeToCodex, "switching from Claude to Codex must omit codexAccess: $claudeToCodex")
    }

    @Test
    fun piSdkIsExcludedFromBulkModelSelectionAndSkippedByPlanner() {
        for (unsupported in listOf("builtin", "pi", "pi-sdk", "kimi-sdk")) {
            assertFalse(isRaftBulkModelSelectableRuntime(unsupported), "expected bulk-unsupported runtime: $unsupported")
        }
        for (selectable in listOf("claude", "codex", "grok", "cursor")) {
            assertTrue(isRaftBulkModelSelectableRuntime(selectable), "expected bulk-selectable runtime: $selectable")
        }

        val piSdkAgent =
            SettingsComputerAgentSnapshot(
                id = "a-pi-sdk",
                name = "PiSdkAgent",
                runtime = "pi-sdk",
                model = "default",
                runtimeConfig =
                    SettingsComputerAgentRuntimeConfig(
                        runtime = "pi-sdk",
                        modelKind = "preset",
                        providerKind = "default",
                    ),
            )
        val piSdkWithoutConfig = piSdkAgent.copy(id = "a-pi-sdk-legacy", runtimeConfig = null)
        assertFalse(raftBulkAgentHasOnlyRebuildableSettings(piSdkAgent))
        assertFalse(raftBulkAgentHasOnlyRebuildableSettings(piSdkWithoutConfig))

        val plan =
            planRaftBulkModelChange(
                agents =
                    listOf(
                        RaftBulkPlanAgent(piSdkAgent, running = true),
                        RaftBulkPlanAgent(piSdkWithoutConfig, running = false),
                    ),
                target = RaftBulkModelTarget(runtime = "claude", model = "opus", reasoningEffort = null),
            )
        assertEquals(0, plan.applyCount)
        assertEquals(0, plan.restartCount)
        assertEquals(0, plan.runningChangeCount)
        assertEquals(
            listOf(
                RaftBulkPlanRow.Skip("a-pi-sdk", RaftBulkSkipReason.CustomSettings),
                RaftBulkPlanRow.Skip("a-pi-sdk-legacy", RaftBulkSkipReason.CustomSettings),
            ),
            plan.rows,
        )
    }

    // Shared `runtimeModelSupportsFastMode` (slock #19747): Opus 5.6 and Sonnet 5.6 have no fast mode.
    @Test
    fun claudeFiveSixModelsDoNotOfferFastMode() {
        assertFalse(raftRuntimeModelSupportsFastMode("claude", "claude-opus-5-6"))
        assertFalse(raftRuntimeModelSupportsFastMode("claude", "claude-sonnet-5-6"))
        assertFalse(raftRuntimeModelSupportsFastMode("claude", "claude-sonnet-5-6[1m]"))
        assertFalse(raftRuntimeModelSupportsFastMode("claude", "claude-opus-4-8"))
        assertTrue(raftRuntimeModelSupportsFastMode("claude", "claude-opus-5-5"))
        assertTrue(raftRuntimeModelSupportsFastMode("claude", "claude-sonnet-5-5"))
        assertTrue(raftRuntimeModelSupportsFastMode("claude", "opus"))
    }

    @Test
    fun bundledClaudeListPutsFiveSixAboveFiveFiveAndKeepsTheDefault() {
        val claude = build.raft.app.model.RUNTIME_MODELS.getValue("claude")
        val ids = claude.map { it.id }
        assertEquals(ids.indexOf("claude-opus-5-5") - 1, ids.indexOf("claude-opus-5-6"))
        assertEquals(ids.indexOf("claude-sonnet-5-5") - 1, ids.indexOf("claude-sonnet-5-6"))
        assertEquals("Claude Opus 5.6", claude.first { it.id == "claude-opus-5-6" }.label)
        assertEquals("Claude Sonnet 5.6", claude.first { it.id == "claude-sonnet-5-6" }.label)
        assertEquals(
            listOf("low", "medium", "high", "xhigh", "max"),
            claude.first { it.id == "claude-opus-5-6" }.supportedReasoningEfforts,
        )
        assertEquals("opus", ids.first())
    }

    @Test
    fun openCodeLoadLocalPluginsParsedAndPreservedInBulkModelChange() {
        assertTrue(raftRuntimeConfigOpenCodeLocalPlugins(SettingsComputerAgentRuntimeConfig(runtime = "opencode", loadLocalPlugins = true)))
        assertFalse(raftRuntimeConfigOpenCodeLocalPlugins(SettingsComputerAgentRuntimeConfig(runtime = "opencode", loadLocalPlugins = false)))
        assertFalse(raftRuntimeConfigOpenCodeLocalPlugins(SettingsComputerAgentRuntimeConfig(runtime = "claude", loadLocalPlugins = true)))
        assertFalse(raftRuntimeConfigOpenCodeLocalPlugins(null))

        val body =
            """
            [
              {
                "id": "oc-on",
                "name": "OpenCodeOn",
                "machineId": "m-1",
                "runtime": "opencode",
                "model": "openai/gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "opencode",
                  "model": { "kind": "preset", "id": "openai/gpt-5.5" },
                  "mode": { "kind": "default" },
                  "loadLocalPlugins": true
                }
              },
              {
                "id": "oc-off",
                "name": "OpenCodeOff",
                "machineId": "m-1",
                "runtime": "opencode",
                "model": "openai/gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "opencode",
                  "model": { "kind": "preset", "id": "openai/gpt-5.5" },
                  "mode": { "kind": "default" },
                  "loadLocalPlugins": false
                }
              },
              {
                "id": "oc-bad-type",
                "name": "OpenCodeBadType",
                "machineId": "m-1",
                "runtime": "opencode",
                "model": "openai/gpt-5.5",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "opencode",
                  "model": { "kind": "preset", "id": "openai/gpt-5.5" },
                  "mode": { "kind": "default" },
                  "loadLocalPlugins": "true"
                }
              },
              {
                "id": "claude-stray",
                "name": "ClaudeStray",
                "machineId": "m-1",
                "runtime": "claude",
                "model": "sonnet",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "claude",
                  "provider": { "kind": "default" },
                  "model": { "kind": "preset", "id": "sonnet" },
                  "mode": { "kind": "default" },
                  "loadLocalPlugins": true
                }
              }
            ]
            """.trimIndent()

        val parsed = requireNotNull(parseSharedSettingsComputerAgents(body, machineId = "m-1")).associateBy { it.id }
        assertTrue(parsed.getValue("oc-on").runtimeConfig?.loadLocalPlugins == true)
        assertFalse(parsed.getValue("oc-off").runtimeConfig?.loadLocalPlugins == true)
        assertFalse(parsed.getValue("oc-bad-type").runtimeConfig?.loadLocalPlugins == true)
        assertFalse(parsed.getValue("claude-stray").runtimeConfig?.loadLocalPlugins == true)

        fun runtimeConfigOf(payload: String) =
            Json.parseToJsonElement(payload).jsonObject.getValue("runtimeConfig").jsonObject

        // OpenCode -> OpenCode preserves loadLocalPlugins: true (slock #19871).
        val stayOn =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = parsed.getValue("oc-on"),
                    target = RaftBulkModelTarget(runtime = "opencode", model = "openai/gpt-6", reasoningEffort = null),
                    restart = false,
                )
            )
        assertEquals("true", stayOn["loadLocalPlugins"]?.jsonPrimitive?.content)

        // OpenCode with loadLocalPlugins=false -> OpenCode omits the key.
        val stayOff =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = parsed.getValue("oc-off"),
                    target = RaftBulkModelTarget(runtime = "opencode", model = "openai/gpt-6", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("loadLocalPlugins" in stayOff, "false loadLocalPlugins must be omitted: $stayOff")

        // OpenCode -> Claude omits loadLocalPlugins.
        val leaveOpenCode =
            runtimeConfigOf(
                buildRaftBulkAgentModelUpdateBody(
                    agent = parsed.getValue("oc-on"),
                    target = RaftBulkModelTarget(runtime = "claude", model = "sonnet", reasoningEffort = null),
                    restart = false,
                )
            )
        assertFalse("loadLocalPlugins" in leaveOpenCode, "non-OpenCode target must omit loadLocalPlugins: $leaveOpenCode")
    }

    // slock #19873 (`bulkChangeModelPlan.test.ts`): newSessionCount follows the server rule.
    @Test
    fun bulkModelChangeNewSessionCountFollowsServerRules() {
        fun planAgent(
            id: String = "a-1",
            runtime: String = "codex",
            model: String = "gpt-5.4",
            reasoningEffort: String? = null,
            running: Boolean = false,
            external: Boolean = false,
            phase: RaftBulkUnfinishedPhase? = null,
        ) =
            RaftBulkPlanAgent(
                agent =
                    SettingsComputerAgentSnapshot(
                        id = id,
                        name = id,
                        runtime = runtime,
                        model = model,
                        reasoningEffort = reasoningEffort,
                        external = external,
                    ),
                running = running,
                phase = phase,
            )

        fun count(agent: RaftBulkPlanAgent, target: RaftBulkModelTarget, drops: Boolean): Int =
            planRaftBulkModelChange(listOf(agent), target, modelChangeDropsSession = drops).newSessionCount

        val toClaudeSonnet = RaftBulkModelTarget(runtime = "claude", model = "sonnet", reasoningEffort = null)
        val toCodex = RaftBulkModelTarget(runtime = "codex", model = "gpt-5", reasoningEffort = null)
        val claudeOpus = planAgent(runtime = "claude", model = "opus")

        for (drops in listOf(false, true)) {
            assertEquals(1, count(planAgent(), toClaudeSonnet, drops), "runtime change (drops=$drops)")
            assertEquals(1, count(planAgent(running = false), toCodex, drops), "Codex model change even stopped (drops=$drops)")
            assertEquals(
                0,
                count(planAgent(model = "gpt-5"), toCodex.copy(reasoningEffort = "high"), drops),
                "Codex reasoning only (drops=$drops)",
            )
            assertEquals(
                0,
                count(planAgent(runtime = "claude", model = "sonnet"), toClaudeSonnet.copy(reasoningEffort = "high"), drops),
                "Claude reasoning only (drops=$drops)",
            )
            assertEquals(0, count(planAgent(runtime = "claude", model = "sonnet"), toClaudeSonnet, drops), "no change (drops=$drops)")
            assertEquals(0, count(planAgent(external = true), toClaudeSonnet, drops), "skipped custom/external (drops=$drops)")
            assertEquals(
                0,
                count(planAgent(runtime = "claude", model = "sonnet", phase = RaftBulkUnfinishedPhase.RestartPending), toClaudeSonnet, drops),
                "restart-only retry (drops=$drops)",
            )
        }
        assertEquals(1, count(claudeOpus, toClaudeSonnet, true), "non-Codex model change on >= 1.25.9 online Computer")
        assertEquals(0, count(claudeOpus, toClaudeSonnet, false), "non-Codex model change on older/offline Computer")
    }

    @Test
    fun modelChangeStartsNewSessionRequiresOnlineComputerAtLeast1259() {
        assertFalse(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "1.25.8", daemonVersion = null))
        assertTrue(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "1.25.9", daemonVersion = null))
        assertTrue(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "1.25.9-rc.1", daemonVersion = null))
        assertTrue(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "1.77.2", daemonVersion = null))
        assertTrue(raftBulkModelChangeStartsNewSession(online = true, computerVersion = null, daemonVersion = "1.77.0"))
        assertTrue(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "", daemonVersion = "1.77.0"))
        assertFalse(raftBulkModelChangeStartsNewSession(online = true, computerVersion = null, daemonVersion = null))
        assertFalse(raftBulkModelChangeStartsNewSession(online = true, computerVersion = "dev", daemonVersion = "1.77.0"))
        assertFalse(raftBulkModelChangeStartsNewSession(online = false, computerVersion = "1.77.2", daemonVersion = null))
    }

    @Test
    fun openCodeBulkReasoningEffortUsesDeclaredOrderAndPassthroughWithoutUndeclaredFallback() {
        // Undeclared (default model, older daemon, fallback list) or variant-free model: nothing offered, reconciles to Default.
        assertEquals(emptyList(), raftBulkReasoningEffortOptions("opencode", null))
        assertEquals(emptyList(), raftBulkReasoningEffortOptions("opencode", emptyList()))
        assertNull(raftBulkReconcileReasoningEffort("opencode", null, null, current = "high"))
        assertNull(raftBulkReconcileReasoningEffort("opencode", emptyList(), null, current = "high"))

        // Live OAR-declared variants preserve declared order, keep minimal/off + passthrough ids, and drop invalid ids.
        val declared = listOf("none", "minimal", "low", "high", "xhigh", "max", "custom-1", "Bad Id", "none")
        assertEquals(
            listOf("none", "minimal", "low", "high", "xhigh", "max", "custom-1"),
            raftBulkReasoningEffortOptions("opencode", declared),
        )
        assertEquals("none", raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = "high", current = "none"))
        assertEquals("minimal", raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = "high", current = "minimal"))
        assertEquals("custom-1", raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = "high", current = "custom-1"))
        assertEquals("none", raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = "none", current = null))
        assertEquals("high", raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = "high", current = "Bad Id"))
        assertNull(raftBulkReconcileReasoningEffort("opencode", declared, defaultEffort = null, current = "unsupported"))

        // Non-passthrough runtimes never leak custom ids like "none".
        assertEquals(listOf("low", "high"), raftBulkReasoningEffortOptions("claude", listOf("none", "low", "high", "custom-1")))
        assertNull(raftBulkReconcileReasoningEffort("claude", listOf("none", "low", "high"), defaultEffort = null, current = "none"))
    }

    @Test
    fun openCodeBulkHydratesRuntimeConfigReasoningEffortAndPreservesPassthroughOnUpdate() {
        // Legacy agents.reasoning_effort column is null for non-legacy values (none, minimal, custom-1);
        // runtimeConfig.reasoningEffort holds the saved variant.
        val body =
            """
            [
              {
                "id": "oc-none",
                "name": "OpenCodeNone",
                "machineId": "m-1",
                "runtime": "opencode",
                "model": "openai/gpt-5.4",
                "reasoningEffort": null,
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "opencode",
                  "model": { "kind": "preset", "id": "openai/gpt-5.4" },
                  "mode": { "kind": "default" },
                  "reasoningEffort": "none",
                  "loadLocalPlugins": true
                }
              },
              {
                "id": "oc-minimal",
                "name": "OpenCodeMinimal",
                "machineId": "m-1",
                "runtime": "opencode",
                "model": "openai/gpt-5.4",
                "runtimeConfig": {
                  "version": 1,
                  "runtime": "opencode",
                  "model": { "kind": "preset", "id": "openai/gpt-5.4" },
                  "mode": { "kind": "default" },
                  "reasoningEffort": "minimal"
                }
              }
            ]
            """.trimIndent()

        val parsed = requireNotNull(parseSharedSettingsComputerAgents(body, machineId = "m-1")).associateBy { it.id }
        val ocNone = parsed.getValue("oc-none")
        val ocMinimal = parsed.getValue("oc-minimal")
        assertEquals("none", ocNone.reasoningEffort)
        assertEquals("minimal", ocMinimal.reasoningEffort)

        // Bulk planner sees exact match as NoChange and clearing back to Default as Change.
        val samePlan =
            planRaftBulkModelChange(
                agents = listOf(RaftBulkPlanAgent(ocNone, running = false)),
                target = RaftBulkModelTarget(runtime = "opencode", model = "openai/gpt-5.4", reasoningEffort = "none"),
            )
        assertEquals(listOf(RaftBulkPlanRow.Skip("oc-none", RaftBulkSkipReason.NoChange)), samePlan.rows)

        val resetToDefaultPlan =
            planRaftBulkModelChange(
                agents = listOf(RaftBulkPlanAgent(ocNone, running = false)),
                target = RaftBulkModelTarget(runtime = "opencode", model = "openai/gpt-5.4", reasoningEffort = null),
            )
        assertEquals(
            listOf(RaftBulkPlanRow.Change("oc-none", runtimeChanges = false, restarts = false)),
            resetToDefaultPlan.rows,
        )

        // PATCH payload preserves passthrough reasoningEffort and loadLocalPlugins on OpenCode -> OpenCode.
        val updateJson =
            Json.parseToJsonElement(
                buildRaftBulkAgentModelUpdateBody(
                    agent = ocNone,
                    target = RaftBulkModelTarget(runtime = "opencode", model = "openai/gpt-5.4", reasoningEffort = "custom-1"),
                    restart = false,
                )
            ).jsonObject
        assertEquals("custom-1", updateJson["reasoningEffort"]?.jsonPrimitive?.content)
        val runtimeConfig = updateJson.getValue("runtimeConfig").jsonObject
        assertEquals("custom-1", runtimeConfig["reasoningEffort"]?.jsonPrimitive?.content)
        assertEquals("true", runtimeConfig["loadLocalPlugins"]?.jsonPrimitive?.content)

        val clearJson =
            Json.parseToJsonElement(
                buildRaftBulkAgentModelUpdateBody(
                    agent = ocNone,
                    target = RaftBulkModelTarget(runtime = "opencode", model = "default", reasoningEffort = null),
                    restart = false,
                )
            ).jsonObject
        assertEquals(JsonNull, clearJson["reasoningEffort"])
        assertEquals(JsonNull, clearJson.getValue("runtimeConfig").jsonObject["reasoningEffort"])
    }
}
