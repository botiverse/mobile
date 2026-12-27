package build.raft.app.model

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentRuntimeConfigTest {

    // ── validateAgentName ──

    @Test
    fun validateAgentNameRejectsReservedNames() {
        assertEquals(
            "Agent name @all is reserved. Choose another name.",
            validateAgentName("all")
        )
        assertEquals(
            "Agent name @humans is reserved. Choose another name.",
            validateAgentName("Humans")
        )
        assertEquals(
            "Agent name @raft is reserved. Choose another name.",
            validateAgentName("RAFT")
        )
        assertEquals(
            "Agent name @s1ack is reserved. Choose another name.",
            validateAgentName("s1ack")
        )
        assertEquals(
            "Agent name @officiai is reserved. Choose another name.",
            validateAgentName("officiaI")
        )
        // People-only reserved handles remain allowed for agents (#17291).
        assertEquals(null, validateAgentName("security"))
        assertEquals(null, validateAgentName("Adrnin"))
        assertEquals(null, validateAgentName("admin"))
        // Mixed-script agent names are rejected with UTS #39 copy (#17270).
        assertEquals(
            "Agent name must use letters from one script only (Latin may be combined with Chinese, Japanese or Korean)",
            validateAgentName("оwner")
        )
        assertEquals(null, validateAgentName("bot中文"))
        assertEquals(null, validateAgentName("ラフトー"))
    }

    // ── Runtimes / models ──

    @Test
    fun runtimesMirrorTheSharedCatalogAndMarkLegacyEntriesDeprecated() {
        // slock packages/shared/src/runtimeCatalog.ts RUNTIMES (Antigravity #15445, DeepSeek Harness #15549, Bottega #17417, Muse Code #18622, Devin CLI #18803, MiniMax Code #18945).
        val ids = RUNTIMES.map { it.id }
        assertEquals(
            listOf(
                "claude", "codex", "grok", "builtin", "antigravity", "kimi-sdk",
                "kimi", "copilot", "cursor", "gemini", "opencode", "pi", "pi-sdk", "qwen", "qoder", "dsh", "bottega", "muse", "devin", "minimax-code"
            ),
            ids
        )
        assertEquals(setOf("kimi", "gemini", "copilot", "pi-sdk"), RUNTIMES.filter { it.deprecated }.map { it.id }.toSet())
        assertEquals(setOf("antigravity", "qwen", "qoder", "dsh", "bottega", "muse", "devin", "minimax-code"), RUNTIMES.filter { it.experimental }.map { it.id }.toSet())
        assertEquals(setOf("bottega", "muse", "minimax-code"), RUNTIMES.filter { it.flagGated }.map { it.id }.toSet())
        assertEquals(listOf("qwen", "qoder", "dsh", "bottega", "muse", "devin", "minimax-code"), OAR_ONLY_RUNTIME_IDS)
        assertEquals("DeepSeek Harness", getRuntimeDisplayName("dsh"))
        assertEquals("Bottega", getRuntimeDisplayName("bottega"))
        assertEquals("Muse Code", getRuntimeDisplayName("muse"))
        assertEquals("MS", RUNTIMES.single { it.id == "muse" }.abbreviation)
        assertEquals("muse", RUNTIMES.single { it.id == "muse" }.binary)
        assertEquals("Devin CLI", getRuntimeDisplayName("devin"))
        assertEquals("DV", RUNTIMES.single { it.id == "devin" }.abbreviation)
        assertEquals("devin", RUNTIMES.single { it.id == "devin" }.binary)
        assertEquals("MiniMax Code", getRuntimeDisplayName("minimax-code"))
        assertEquals("MM", RUNTIMES.single { it.id == "minimax-code" }.abbreviation)
        assertEquals("mcode", RUNTIMES.single { it.id == "minimax-code" }.binary)
        assertEquals("Cursor", getRuntimeDisplayName("cursor"))
        assertEquals("Cursor", RUNTIMES.single { it.id == "cursor" }.displayName)
        // DeepSeek Harness & Bottega: effort per model, only the levels the Computer lists for it (slock #15549, #17417).
        assertTrue(supportsRuntimeReasoningEffort("dsh"))
        assertFalse(runtimeOffersUndeclaredReasoningEfforts("dsh"))
        assertTrue(supportsRuntimeReasoningEffort("bottega"))
        assertFalse(runtimeOffersUndeclaredReasoningEfforts("bottega"))
        assertTrue(supportsRuntimeReasoningEffort("muse"))
        assertTrue(runtimeOffersUndeclaredReasoningEfforts("muse"))
        assertTrue(supportsRuntimeReasoningEffort("devin"))
        assertTrue(runtimeOffersUndeclaredReasoningEfforts("devin"))
        assertFalse(supportsRuntimeReasoningEffort("minimax-code"))
        assertTrue(isReasoningEffortOfferedOnRuntime("bottega", "off"))
        assertTrue(isReasoningEffortOfferedOnRuntime("bottega", "minimal"))
        assertFalse(isReasoningEffortOfferedOnRuntime("dsh", "off"))
        assertFalse(isReasoningEffortOfferedOnRuntime("muse", "off"))
        assertFalse(isReasoningEffortOfferedOnRuntime("devin", "off"))
        assertFalse(isReasoningEffortOfferedOnRuntime("claude", "minimal"))
        assertEquals("default", getDefaultModel("bottega"))
        assertEquals("default", getDefaultModel("muse"))
        assertEquals("default", getDefaultModel("devin"))
        assertEquals("default", getDefaultModel("minimax-code"))
        assertEquals("Kimi CLI", RUNTIMES.single { it.id == "kimi" }.displayName)
    }

    @Test
    fun piSdkIsDeprecatedLegacySdkDistinctFromExternalPiCli() {
        val pi = RUNTIMES.single { it.id == "pi" }
        assertEquals("Pi", pi.displayName)
        assertEquals("PI", pi.abbreviation)
        assertEquals("pi", pi.binary)
        assertTrue(pi.supported)
        assertFalse(pi.deprecated)
        assertEquals("Pi", getRuntimeDisplayName("pi"))

        val piSdk = RUNTIMES.single { it.id == "pi-sdk" }
        assertEquals("Pi (Legacy SDK)", piSdk.displayName)
        assertEquals("PS", piSdk.abbreviation)
        assertEquals("", piSdk.binary)
        assertTrue(piSdk.supported)
        assertTrue(piSdk.deprecated)
        assertEquals("Pi (Legacy SDK)", getRuntimeDisplayName("pi-sdk"))

        // Phase 3 (slock #17309): `pi-sdk` is deprecated "Pi (Legacy SDK)" (hidden from new/switch
        // selectors, shown as deprecated for existing migrated agents), while `pi` is external CLI "Pi".
        assertTrue(isRuntimeDeprecated("pi-sdk"))
        assertTrue(isRuntimeDeprecated(" pi-sdk "))

        for (deprecatedId in listOf("kimi", "gemini", "copilot", "pi-sdk")) {
            assertTrue(isRuntimeDeprecated(deprecatedId), deprecatedId)
        }
        for (activeId in listOf("pi", "claude", "codex", "unknown")) {
            assertFalse(isRuntimeDeprecated(activeId), activeId)
        }

        // Reasoning effort, default model, and controlled env scrub keys match pi (slock #17358/#17309).
        assertTrue("pi-sdk" in REASONING_EFFORT_RUNTIMES)
        assertTrue(supportsRuntimeReasoningEffort("pi-sdk"))
        assertEquals("default", getDefaultModel("pi-sdk"))
        assertEquals("Configured Default / Auto", getModelLabel("pi-sdk", "default"))
        assertTrue(isControlledRuntimeEnvKey("pi-sdk", "DEEPSEEK_API_KEY"))
        assertTrue(isControlledRuntimeEnvKey("pi-sdk", "deepseek_api_key"))
        assertFalse(isControlledRuntimeEnvKey("pi-sdk", "OPENAI_API_KEY"))
        assertEquals(
            mapOf("HTTP_PROXY" to "http://proxy:8080"),
            stripControlledRuntimeEnvVars("pi-sdk", mapOf("DEEPSEEK_API_KEY" to "sk-1", "HTTP_PROXY" to "http://proxy:8080"))
        )
    }

    @Test
    fun getDefaultModelFallsBackToSonnetForUnknownRuntime() {
        assertEquals("sonnet", getDefaultModel("unknown-runtime"))
        assertEquals("opus", getDefaultModel("claude"))
        assertEquals("default", getDefaultModel("kimi"))
    }

    @Test
    fun theModelTableMirrorsSlockStaging() {
        // slock packages/shared/src/index.ts RUNTIME_MODELS at origin/staging 0b369d1aef.
        assertEquals(
            listOf("external", "builtin", "claude", "codex", "grok", "antigravity", "copilot", "cursor", "gemini", "opencode", "pi", "pi-sdk", "kimi", "kimi-sdk", "bottega", "muse", "devin", "minimax-code"),
            RUNTIME_MODELS.keys.toList()
        )
        // Defaults (the first row): none of these falls through to Claude's "sonnet" any more.
        assertEquals("gpt-6.1-sol", getDefaultModel("codex"))
        assertEquals("grok-4.5", getDefaultModel("grok"))
        assertEquals("deepseek/deepseek-v4-pro", getDefaultModel("builtin"))
        assertEquals("kimi-code/kimi-for-coding", getDefaultModel("kimi-sdk"))
        assertEquals("external", getDefaultModel("external"))
        assertEquals("External agent", getModelLabel("external", "external"))
        assertEquals(
            listOf(
                "gpt-6.1-sol", "gpt-6-astra", "gpt-6-sol", "gpt-6-luna", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna",
                "gpt-5.5", "gpt-5.4", "gpt-5.3-codex", "gpt-5.3-codex-spark", "gpt-5.2-codex", "gpt-5.2",
                "gpt-5.1-codex-max", "gpt-5.1-codex", "gpt-5-codex", "gpt-5"
            ),
            RUNTIME_MODELS.getValue("codex").map { it.id }
        )
        val sol61 = RUNTIME_MODELS.getValue("codex").first()
        assertEquals(
            RuntimeModelInfo(
                "gpt-6.1-sol",
                "GPT-6.1 Sol",
                verified = "launchable",
                supportedReasoningEfforts = listOf("low", "medium", "high", "xhigh", "max", "ultra"),
                defaultReasoningEffort = "low"
            ),
            sol61
        )
        assertEquals("GPT-6-Astra", getModelLabel("codex", "gpt-6-astra"))
        assertEquals(listOf("low", "medium", "high", "xhigh", "max"), RUNTIME_MODELS.getValue("codex").single { it.id == "gpt-6-luna" }.supportedReasoningEfforts)
        assertEquals(
            listOf(
                RuntimeModelInfo("grok-4.5", "Grok 4.5", verified = "launchable", supportedReasoningEfforts = listOf("high", "medium", "low"), defaultReasoningEffort = "high"),
                RuntimeModelInfo("grok-4.6", "Grok 4.6", verified = "suggestion_only"),
                RuntimeModelInfo("grok-composer-2.5-fast", "Composer 2.5", verified = "launchable")
            ),
            RUNTIME_MODELS.getValue("grok")
        )
        // Built-in Pi: every Pi provider's models (slock PI_BUILTIN_PROVIDER_MODELS, Pi SDK 1.9.0 / OAR 0.148.0), all launchable.
        val builtin = RUNTIME_MODELS.getValue("builtin")
        val builtinIds = builtin.map { it.id }.toSet()
        assertEquals(1185, builtin.size)
        assertEquals(builtin.size, builtinIds.size)
        assertTrue(builtin.all { it.verified == "launchable" && it.label.isNotBlank() })
        assertEquals("DeepSeek V4.1 Flash", getModelLabel("builtin", "deepseek/deepseek-flash"))
        assertEquals("MiniMax-M4", getModelLabel("builtin", "minimax/MiniMax-M4"))
        assertEquals("MiniMax-M4", getModelLabel("builtin", "minimax-cn/MiniMax-M4"))
        assertEquals("Kimi K3.1 Pro", getModelLabel("builtin", "qwen-token-plan/kimi-k3.1-pro"))
        assertEquals("GLM-5.4", getModelLabel("builtin", "qwen-token-plan/glm-5.4"))
        assertTrue("ant-ling/Ling-3.1-flash" in builtinIds)
        assertTrue("qwen-token-plan-individual/qwen4-max" in builtinIds)
        assertTrue("qwen-token-plan-individual-cn/qwen4-max" in builtinIds)
        assertTrue("openrouter/anthropic/claude-mythos-5.2" in builtinIds)
        assertEquals("Hy4 Flash", getModelLabel("builtin", "vercel-ai-gateway/tencent/hy4-flash"))
        assertTrue("vercel-ai-gateway/subquadratic/subq-savant-1.4" in builtinIds)
        assertFalse("qwen-token-plan/glm-5" in builtinIds)
        assertFalse("qwen-token-plan-cn/glm-5" in builtinIds)
        assertFalse("openrouter/amazon/nova-premier-v1" in builtinIds)
        assertFalse("vercel-ai-gateway/recursive/flint-v1.0" in builtinIds)
        assertFalse("ant-ling/Ring-2.6-1T" in builtinIds)
        assertFalse("ant-ling/Ling-2.6-1T" in builtinIds)
        assertFalse("qwen-token-plan/qwen4-max-preview" in builtinIds)
        assertFalse("openrouter/inclusionai/ling-3.2-flash:free" in builtinIds)
        assertFalse("together/openai/gpt-oss-120b" in builtinIds)
        // OpenCode: slock formatRuntimeProviderModelLabel.
        assertEquals("Claude Opus 4.5 · Anthropic via OpenRouter", getModelLabel("opencode", "openrouter/anthropic/claude-opus-4.5"))
    }

    @Test
    fun codexPresentationPrefersTheBundledDefaultAndOrdersPresetsWhenMachineSurfacedIt() {
        val presentation =
            canonicalizeRuntimeModelPresentation(
                runtimeId = "codex",
                models =
                    listOf(
                        RuntimeModelInfo("gpt-5.5", "GPT-5.5"),
                        RuntimeModelInfo("gpt-5.6-sol", "GPT-5.6 Sol"),
                        RuntimeModelInfo("gpt-6-luna", "GPT-6 Luna"),
                        RuntimeModelInfo("gpt-6.1-sol", "GPT-6.1 Sol"),
                        RuntimeModelInfo("gpt-6-astra", "GPT-6-Astra"),
                        RuntimeModelInfo("gpt-5.4", "GPT-5.4"),
                        RuntimeModelInfo("host-only", "Host only")
                    ),
                machineDefault = "gpt-5.5"
            )

        assertEquals("gpt-6.1-sol", presentation.defaultModel)
        assertEquals(
            listOf("gpt-6.1-sol", "gpt-6-astra", "gpt-6-luna", "gpt-5.6-sol", "gpt-5.5", "gpt-5.4", "host-only"),
            presentation.models.map { it.id }
        )
    }

    @Test
    fun freePlanLimitsAgentsToFive() {
        val limits = getEffectiveLimits(ServerPlan.free)
        assertEquals(5, limits.maxAgents)
        assertEquals(2, limits.maxMachines)
    }

    // ── JSON round-trip ──

    @Test
    fun runtimeConfigJsonRoundTrips() {
        val cfg =
            RuntimeConfig(
                runtime = "claude",
                model = RuntimeModelConfig.Preset("sonnet"),
                mode = RuntimeModeConfig.Fast,
                reasoningEffort = "high",
                envVars = mapOf("FOO" to "bar")
            )
        val json = Json.encodeToString(RuntimeConfig.serializer(), cfg)
        val decoded = Json.decodeFromString(RuntimeConfig.serializer(), json)
        assertEquals(cfg, decoded)
        // RuntimeConfig must mirror the TypeScript contract: tagged unions use
        // a lowercase `kind`, not Kotlin class names.
        assertTrue(json.contains(""""mode":{"kind":"fast"}"""), "json should carry mode=fast, was: $json")
        assertTrue(json.contains(""""model":{"kind":"preset","id":"sonnet"}"""), "json should carry model preset, was: $json")
        assertTrue(json.contains("\"reasoningEffort\":\"high\""), "json should carry reasoningEffort=high")
    }

    @Test
    fun openCodeReasoningEffortPrimitivesAndPassthroughMatchSlock20201() {
        assertTrue("opencode" in REASONING_EFFORT_RUNTIMES)
        assertTrue(supportsRuntimeReasoningEffort("opencode"))
        assertTrue("opencode" in OFF_MINIMAL_REASONING_EFFORT_RUNTIMES)
        assertTrue(isReasoningEffortOfferedOnRuntime("opencode", "off"))
        assertTrue(isReasoningEffortOfferedOnRuntime("opencode", "minimal"))
        assertTrue(isReasoningEffortOfferedOnRuntime("opencode", "high"))
        assertFalse(runtimeOffersUndeclaredReasoningEfforts("opencode"))
        assertTrue("opencode" in PASSTHROUGH_REASONING_EFFORT_RUNTIMES)
        assertTrue("codex" in PASSTHROUGH_REASONING_EFFORT_RUNTIMES)

        // Passthrough accepts lowercase runtime-native variant ids outside the shared catalog.
        assertTrue(isPassthroughReasoningEffort("opencode", "none"))
        assertTrue(isPassthroughReasoningEffort("opencode", "custom-1"))
        assertTrue(isPassthroughReasoningEffort("opencode", "a" + "1".repeat(31)))
        assertFalse(isPassthroughReasoningEffort("opencode", "a" + "1".repeat(32)))
        assertFalse(isPassthroughReasoningEffort("opencode", "high"))
        assertFalse(isPassthroughReasoningEffort("opencode", "minimal"))
        assertFalse(isPassthroughReasoningEffort("opencode", "Bad Id"))
        assertFalse(isPassthroughReasoningEffort("opencode", ""))
        assertFalse(isPassthroughReasoningEffort("claude", "none"))
        assertFalse(isPassthroughReasoningEffort("bottega", "none"))

        assertEquals(
            listOf("none", "custom-1"),
            passthroughReasoningEfforts("opencode", listOf("none", "minimal", "high", "custom-1", "none", "Bad Id")),
        )
        assertEquals(
            emptyList(),
            passthroughReasoningEfforts("claude", listOf("none", "custom-1")),
        )

        // Mirrors slock packages/shared/src/runtimeModels.test.ts (#20201): declared-order known +
        // off/minimal + passthrough variants, deduplicated, dropping invalid ids.
        assertEquals(
            listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "custom-1"),
            declaredOrderReasoningEfforts(
                "opencode",
                listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "custom-1", "Bad Id", "none"),
            ),
        )
        // Codex is also passthrough, but rejects Pi/OpenCode's off & minimal while keeping known & custom ids.
        assertEquals(
            listOf("low", "high", "persistent", "custom-tier"),
            declaredOrderReasoningEfforts("codex", listOf("off", "minimal", "low", "high", "persistent", "custom-tier", "Bad Id")),
        )
    }
}
