package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.RuntimeAuthAccountLabel
import build.raft.app.model.RuntimeAuthLoginEventPushed
import build.raft.app.model.RuntimeAuthLoginOutcome
import build.raft.app.model.RuntimeAuthLoginResultPushed
import build.raft.app.model.RuntimeAuthLoginStep
import build.raft.app.model.RuntimeAuthUpdated
import build.raft.app.model.ServerId
import build.raft.app.runPortableCoroutineTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runtime sign-in from the app, against the wire contract at botiverse/slock staging
 * 853c6998bcef45df5c25e63b1035e2388608721d: packages/shared/src/runtimeAuth.ts (schemas; vectors from
 * runtimeAuth.test.ts), packages/server/src/routes/runtimeAuthRoutes.ts (routes and bodies; the read
 * from runtimeAuth.api.test.ts) and services/agentOrchestrator.ts `relayRuntimeAuthLogin` (pushes).
 */
class RuntimeAuthContractTest {
    @Test
    fun readCarriesEachRuntimesStatusTheComputersRuntimesAndWhoMayAct() {
        // runtimeAuth.api.test.ts stored report + runtimeAuth.test.ts Pi and Grok status vectors.
        val view =
            Json.parseToJsonElement(
                """
                {"status":{"collectedAt":"2026-11-11T10:00:00.000Z","runtimes":{
                  "claude":{"kind":"logged_in","account":{"maskedLabel":"a***@example.com","planLabel":"Max"}},
                  "codex":{"kind":"unavailable","reason":"not_installed"},
                  "grok":{"kind":"logged_in","account":{"methodLabel":"grok.com"}},
                  "antigravity":{"kind":"logged_out"},
                  "pi":{"kind":"logged_in","providers":[
                    {"id":"anthropic","label":"Anthropic","method":"oauth","subscription":true},
                    {"id":"deepseek","label":"DeepSeek","method":"api_key"}]},
                  "brand-new":{"kind":"logged_in"},
                  "qoder":{"kind":"something_new"}}},
                 "availability":"ok","runtimes":["claude","codex","grok","pi","future"],"logoutRuntimes":["claude","codex","grok","pi"],"canAct":true}
                """.trimIndent()
            ).toRuntimeAuthView()!!
        assertTrue(view.canAct)
        assertEquals(RuntimeAuthAvailability.Ok, view.availability)
        assertEquals(
            RuntimeAuthStatus.LoggedIn(RuntimeAuthAccountLabel(maskedLabel = "a***@example.com", planLabel = "Max")),
            view.statusOf(RuntimeAuthRuntime.Claude),
        )
        assertEquals("a***@example.com · Max", (view.statusOf(RuntimeAuthRuntime.Claude) as RuntimeAuthStatus.LoggedIn).account?.text)
        assertEquals(RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled), view.statusOf(RuntimeAuthRuntime.Codex))
        assertEquals(RuntimeAuthStatus.LoggedOut(), view.statusOf(RuntimeAuthRuntime.Antigravity))
        assertEquals(
            listOf(
                RuntimeAuthSignedInProvider("anthropic", "Anthropic", apiKey = false, subscription = true),
                RuntimeAuthSignedInProvider("deepseek", "DeepSeek", apiKey = true),
            ),
            (view.statusOf(RuntimeAuthRuntime.Pi) as RuntimeAuthStatus.LoggedIn).providers,
        )
        assertNull(view.statusOf(RuntimeAuthRuntime.Qoder), "an unknown kind is no status")
        assertEquals(listOf(RuntimeAuthRuntime.Claude, RuntimeAuthRuntime.Codex, RuntimeAuthRuntime.Grok, RuntimeAuthRuntime.Pi), view.runtimes)
        // Antigravity is not in `runtimes`: this Computer does not sign it in from here, and no sign-out without `logoutRuntimes`.
        assertFalse(view.computerSupports(RuntimeAuthRuntime.Antigravity))
        assertTrue(view.computerSignsOut(RuntimeAuthRuntime.Grok))
        assertFalse(view.computerSignsOut(RuntimeAuthRuntime.Qoder), "Qoder has no logout")
    }

    @Test
    fun aServerThatOmitsTheRuntimeListsSignsInClaudeAndCodexOnly() {
        val view = Json.parseToJsonElement("""{"status":null,"availability":"ok","canAct":true}""").toRuntimeAuthView()!!
        assertTrue(view.computerSupports(RuntimeAuthRuntime.Codex))
        assertFalse(view.computerSupports(RuntimeAuthRuntime.Kimi))
        // Web `runtimeAuthComputerSignsOut` without `logoutRuntimes`: Antigravity's logout needs a newer daemon.
        val older = view.copy(runtimes = listOf(RuntimeAuthRuntime.Claude, RuntimeAuthRuntime.Antigravity))
        assertTrue(older.computerSignsOut(RuntimeAuthRuntime.Claude))
        assertFalse(older.computerSignsOut(RuntimeAuthRuntime.Antigravity))
    }

    @Test
    fun raftRuntimesMapToTheirSignIn() {
        assertEquals(RuntimeAuthRuntime.Kimi, RuntimeAuthRuntime.forRaftRuntime("kimi-sdk"))
        assertEquals(RuntimeAuthRuntime.Pi, RuntimeAuthRuntime.forRaftRuntime("pi"))
        assertEquals(RuntimeAuthRuntime.Pi, RuntimeAuthRuntime.forRaftRuntime("pi-sdk"))
        assertNull(RuntimeAuthRuntime.forRaftRuntime("kimi"), "the deprecated Kimi CLI has none")
        assertNull(RuntimeAuthRuntime.forRaftRuntime("builtin"), "nor Built-in Pi")
        assertEquals(RuntimeAuthRuntime.Grok, RuntimeAuthRuntime.forRaftRuntime("grok"))
        assertEquals(RuntimeAuthLoginRegion.entries, RuntimeAuthRuntime.Kimi.regionChoices)
        assertNull(RuntimeAuthRuntime.Kimi.defaultRegion)
        assertEquals(listOf(RuntimeAuthLoginRegion.Global, RuntimeAuthLoginRegion.MainlandCn), RuntimeAuthRuntime.MinimaxCode.regionChoices)
        assertEquals(RuntimeAuthLoginRegion.Global, RuntimeAuthRuntime.MinimaxCode.defaultRegion)
        assertTrue(RuntimeAuthRuntime.Qwen.hasProviderKey)
        assertFalse(RuntimeAuthRuntime.Pi.hasProviderKey, "Pi's keys are per-provider sign-ins")
        assertEquals("npm install -g @openai/codex", RUNTIME_INSTALL_COMMANDS["codex"])
        assertEquals("npm install -g @earendil-works/pi-coding-agent", RUNTIME_INSTALL_COMMANDS["pi"])
        assertEquals("npm install -g @botiverse/bottega", RUNTIME_INSTALL_COMMANDS["bottega"])
        assertEquals("curl -fsSL https://dev.meta.ai/install.sh | bash", RUNTIME_INSTALL_COMMANDS["muse"])
        assertEquals("curl -fsSL https://cli.devin.ai/install.sh | bash", RUNTIME_INSTALL_COMMANDS["devin"])
        assertEquals("npm install -g @minimax-ai/code", RUNTIME_INSTALL_COMMANDS["minimax-code"])
        assertEquals("curl https://cursor.com/install -fsS | bash", RUNTIME_INSTALL_COMMANDS["cursor"])
        assertEquals(RuntimeAuthRuntime.Muse, RuntimeAuthRuntime.forRaftRuntime("muse"))
        assertEquals(RuntimeAuthRuntime.Muse, RuntimeAuthRuntime.fromWire("muse"))
        assertTrue(RuntimeAuthRuntime.Muse.supports(RuntimeAuthAction.Login))
        assertTrue(RuntimeAuthRuntime.Muse.supports(RuntimeAuthAction.Logout))
        assertFalse(RuntimeAuthRuntime.Muse.statusOnly)
        assertEquals(RuntimeAuthRuntime.Devin, RuntimeAuthRuntime.forRaftRuntime("devin"))
        assertEquals(RuntimeAuthRuntime.Devin, RuntimeAuthRuntime.fromWire("devin"))
        assertTrue(RuntimeAuthRuntime.Devin.supports(RuntimeAuthAction.Login))
        assertTrue(RuntimeAuthRuntime.Devin.supports(RuntimeAuthAction.Logout))
        assertFalse(RuntimeAuthRuntime.Devin.supports(RuntimeAuthAction.ConnectProvider))
        assertFalse(RuntimeAuthRuntime.Devin.statusOnly)
        assertEquals(RuntimeAuthRuntime.MinimaxCode, RuntimeAuthRuntime.forRaftRuntime("minimax-code"))
        assertEquals(RuntimeAuthRuntime.MinimaxCode, RuntimeAuthRuntime.fromWire("minimax-code"))
        assertTrue(RuntimeAuthRuntime.MinimaxCode.supports(RuntimeAuthAction.Login))
        assertFalse(RuntimeAuthRuntime.MinimaxCode.supports(RuntimeAuthAction.Logout))
        assertFalse(RuntimeAuthRuntime.MinimaxCode.statusOnly)

        val devinView =
            Json.parseToJsonElement(
                """
                {"status":{"collectedAt":"2026-12-15T13:00:00Z","runtimes":{
                  "devin":{"kind":"logged_in","account":{"maskedLabel":"a****@example.com","planLabel":"Pro","methodLabel":"Devin"}}}},
                 "availability":"ok","runtimes":["claude","devin"],"logoutRuntimes":["claude","devin"],"canAct":true}
                """.trimIndent()
            ).toRuntimeAuthView()!!
        val devinStatus = assertIs<RuntimeAuthStatus.LoggedIn>(devinView.statusOf(RuntimeAuthRuntime.Devin))
        assertEquals(
            RuntimeAuthAccountLabel(maskedLabel = "a****@example.com", planLabel = "Pro", methodLabel = "Devin"),
            devinStatus.account,
        )
        assertTrue(devinView.computerSupports(RuntimeAuthRuntime.Devin))
        assertTrue(devinView.computerSignsOut(RuntimeAuthRuntime.Devin))

        val olderComputerDevinView =
            Json.parseToJsonElement(
                """
                {"status":{"collectedAt":"2026-12-15T13:00:00Z","runtimes":{"devin":{"kind":"logged_out"}}},
                 "availability":"ok","runtimes":["claude","codex"],"logoutRuntimes":["claude","codex"],"canAct":true}
                """.trimIndent()
            ).toRuntimeAuthView()!!
        assertFalse(olderComputerDevinView.computerSupports(RuntimeAuthRuntime.Devin))
        assertFalse(olderComputerDevinView.computerSignsOut(RuntimeAuthRuntime.Devin))

        val minimaxView =
            Json.parseToJsonElement(
                """
                {"status":{"collectedAt":"2026-12-12T08:00:00Z","runtimes":{
                  "minimax-code":{"kind":"unknown"}},"installable":["minimax-code"]},
                 "availability":"ok","runtimes":["claude","minimax-code"],"logoutRuntimes":["claude"],"runtimeInstall":true,"installableRuntimes":["minimax-code"],"canAct":true}
                """.trimIndent()
            ).toRuntimeAuthView()!!
        assertEquals(RuntimeAuthStatus.Unknown, minimaxView.statusOf(RuntimeAuthRuntime.MinimaxCode))
        assertTrue(minimaxView.computerSupports(RuntimeAuthRuntime.MinimaxCode))
        assertFalse(minimaxView.computerSignsOut(RuntimeAuthRuntime.MinimaxCode))
        assertTrue(minimaxView.installOffered(RuntimeAuthRuntime.MinimaxCode))
    }

    @Test
    fun museAccountTrainingOptInParsesAcrossStatusAndLoginOutcome() {
        val view =
            Json.parseToJsonElement(
                """
                {"status":{"collectedAt":"2026-12-08T00:00:00Z","runtimes":{
                  "muse":{"kind":"logged_in","account":{"methodLabel":"accountLogin","trainingOptIn":false}}}},
                 "availability":"ok","runtimes":["muse"],"logoutRuntimes":["muse"],"canAct":true}
                """.trimIndent()
            ).toRuntimeAuthView()!!
        val museStatus = assertIs<RuntimeAuthStatus.LoggedIn>(view.statusOf(RuntimeAuthRuntime.Muse))
        assertEquals(RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = false), museStatus.account)
        assertTrue(view.computerSupports(RuntimeAuthRuntime.Muse))
        assertTrue(view.computerSignsOut(RuntimeAuthRuntime.Muse))

        val outcomeTrue =
            Json.parseToJsonElement("""{"kind":"logged_in","account":{"methodLabel":"accountLogin","trainingOptIn":true}}""")
                .toRuntimeAuthLoginOutcome()
        assertEquals(
            RuntimeAuthLoginOutcome.LoggedIn(RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = true)),
            outcomeTrue,
        )
        val outcomeOmitted =
            Json.parseToJsonElement("""{"kind":"logged_in","account":{"methodLabel":"accountLogin"}}""")
                .toRuntimeAuthLoginOutcome()
        assertEquals(
            RuntimeAuthLoginOutcome.LoggedIn(RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = null)),
            outcomeOmitted,
        )
    }

    @Test
    fun loginStepsParseAsTheStrictSchemaReadsThem() {
        fun step(json: String) = Json.parseToJsonElement(json).toRuntimeAuthLoginStep()
        assertEquals(
            RuntimeAuthLoginStep.DeviceCode("ABCD-1234", "https://accounts.x.ai/oauth2/device?user_code=ABCD-1234", 900),
            step("""{"kind":"device_code","userCode":"ABCD-1234","verificationUri":"https://accounts.x.ai/oauth2/device?user_code=ABCD-1234","expiresInSeconds":900}"""),
        )
        assertEquals(
            RuntimeAuthLoginStep.AuthUrl("https://claude.ai/oauth/authorize?code=true"),
            step("""{"kind":"auth_url","url":"https://claude.ai/oauth/authorize?code=true","instructions":"Open this URL to sign in."}"""),
        )
        assertEquals(RuntimeAuthLoginStep.CodePrompt(retry = true), step("""{"kind":"code_prompt","retry":true}"""))
        assertEquals(RuntimeAuthLoginStep.Info("Waiting"), step("""{"kind":"info","message":"Waiting"}"""))
        assertNull(step("""{"kind":"auth_url","url":"http://claude.ai/oauth"}"""), "https only")
        assertNull(step("""{"kind":"device_code","userCode":"A","verificationUri":"https://x.ai","expiresInSeconds":0}"""))
        assertNull(step("""{"kind":"info","message":"x","token":"secret"}"""), "an extra field")
        assertNull(step("""{"kind":"browser_opened"}"""))

        // slock#18993 (Pi Google AI Ultra): info accepts up to 1000 chars (never truncating disclosure terms),
        // while auth_url.instructions and code_prompt.message keep their 500-char limit.
        val ultraNotice =
            "Requests on the Google AI Ultra plan follow Google's Unpaid Services terms.\n" +
                "  Unpaid Services terms: https://ai.google.dev/gemini-api/terms#unpaid-services"
        assertEquals(
            RuntimeAuthLoginStep.Info(ultraNotice),
            step("""{"kind":"info","message":${kotlinx.serialization.json.JsonPrimitive(ultraNotice)}}"""),
        )
        val infoAtLimit = "x".repeat(RUNTIME_AUTH_LOGIN_INFO_MAX_LENGTH)
        assertEquals(
            RuntimeAuthLoginStep.Info(infoAtLimit),
            step("""{"kind":"info","message":"$infoAtLimit"}"""),
        )
        assertNull(step("""{"kind":"info","message":"${"x".repeat(RUNTIME_AUTH_LOGIN_INFO_MAX_LENGTH + 1)}"}"""))

        val promptAtLimit = "a".repeat(500)
        assertEquals(
            RuntimeAuthLoginStep.AuthUrl("https://claude.ai/oauth/authorize"),
            step("""{"kind":"auth_url","url":"https://claude.ai/oauth/authorize","instructions":"$promptAtLimit"}"""),
        )
        assertNull(
            step("""{"kind":"auth_url","url":"https://claude.ai/oauth/authorize","instructions":"${"a".repeat(501)}"}"""),
            "auth_url.instructions keeps its 500-char bound",
        )
        assertEquals(
            RuntimeAuthLoginStep.CodePrompt(promptAtLimit, retry = false),
            step("""{"kind":"code_prompt","message":"$promptAtLimit"}"""),
        )
        assertNull(
            step("""{"kind":"code_prompt","message":"${"a".repeat(501)}"}"""),
            "code_prompt.message keeps its 500-char bound",
        )

        // slock#18993: pasted code / localhost callback URL bound raised from 1024 to 8192 chars.
        val longCallbackUrl = "http://localhost:8085/oauth2callback?code=" + "c".repeat(2048) + "&state=s"
        assertTrue(isRuntimeAuthPastedCode(longCallbackUrl))
        assertTrue(isRuntimeAuthPastedCode("c".repeat(RUNTIME_AUTH_PASTED_CODE_MAX_LENGTH)))
        assertFalse(isRuntimeAuthPastedCode("c".repeat(RUNTIME_AUTH_PASTED_CODE_MAX_LENGTH + 1)))
        assertFalse(isRuntimeAuthPastedCode(""))
        assertFalse(isRuntimeAuthPastedCode("abc\ndef"))
        assertFalse(isRuntimeAuthPastedCode("abc\u007fdef"))
    }

    @Test
    fun loginAndLogoutResultsParseEveryKind() {
        fun outcome(json: String) = Json.parseToJsonElement(json).toRuntimeAuthLoginOutcome()
        assertEquals(RuntimeAuthLoginOutcome.LoggedIn(RuntimeAuthAccountLabel(methodLabel = "grok.com")), outcome("""{"kind":"logged_in","account":{"methodLabel":"grok.com"}}"""))
        assertEquals(RuntimeAuthLoginOutcome.Failed("interaction_failed"), outcome("""{"kind":"failed","reason":"interaction_failed"}"""))
        assertEquals(RuntimeAuthLoginOutcome.Unsupported("version_unsupported"), outcome("""{"kind":"unsupported","reason":"version_unsupported"}"""))
        assertEquals(RuntimeAuthLoginOutcome.Busy, outcome("""{"kind":"busy"}"""))
        assertNull(outcome("""{"kind":"failed","reason":"brand_new"}"""))

        fun logout(json: String) = Json.parseToJsonElement(json).toRuntimeAuthLogoutResult()
        assertEquals(RuntimeAuthLogoutResult.LoggedOut, logout("""{"kind":"logged_out"}"""))
        assertEquals(RuntimeAuthLogoutResult.Failed("still_logged_in"), logout("""{"kind":"failed","reason":"still_logged_in"}"""))
        assertNull(logout("""{"kind":"failed","reason":"not_logged_in"}"""), "a login reason is no logout reason")
    }

    @Test
    fun piProvidersCarryTheirSignInWays() {
        // runtimeAuth.test.ts "lists a Pi provider with its sign-in ways".
        val result =
            Json.parseToJsonElement(
                """
                {"kind":"listed","providers":[
                  {"id":"anthropic","label":"Anthropic","configured":true,"endpoint":{"kind":"fixed"},"needsModelIds":false,
                   "signIn":{"oauth":{"label":"Anthropic (Claude Pro/Max)","subscription":true,"flow":"paste_code"},
                             "apiKey":{"label":"Anthropic API key","entry":"key"},"stored":"oauth"}},
                  {"id":"amazon-bedrock","label":"Amazon Bedrock","configured":false,"endpoint":{"kind":"fixed"},"needsModelIds":false,
                   "signIn":{"apiKey":{"label":"Amazon Bedrock","entry":"more_fields"}}}]}
                """.trimIndent()
            ).toRuntimeAuthProvidersResult()
        val listed = assertIs<RuntimeAuthProvidersResult.Listed>(result)
        assertEquals(
            RuntimeAuthProvider(
                id = "anthropic",
                label = "Anthropic",
                oauthLabel = "Anthropic (Claude Pro/Max)",
                oauthFlow = RuntimeAuthProviderOAuthFlow.PasteCode,
                apiKeyEntry = RuntimeAuthProviderKeyEntry.Key,
                stored = "oauth",
                configured = true,
            ),
            listed.providers.first(),
        )
        assertEquals(RuntimeAuthProviderKeyEntry.MoreFields, listed.providers[1].apiKeyEntry)
        assertNull(
            Json.parseToJsonElement(
                """{"kind":"listed","providers":[{"id":"x","label":"X","configured":false,"endpoint":{"kind":"fixed"},"needsModelIds":false,"signIn":{"oauth":{"label":"X","subscription":false,"flow":"browser"}}}]}"""
            ).toRuntimeAuthProvidersResult(),
            "a flow it does not know",
        )
        // slock #14378 (staging fa3b81be1): OpenCode lists every OAuth sign-in of a provider, and
        // an odd method label drops that method only; its stored accounts claim no subscription.
        val opencode =
            assertIs<RuntimeAuthProvidersResult.Listed>(
                Json.parseToJsonElement(
                    """
                    {"kind":"listed","providers":[{"id":"github-copilot","label":"GitHub Copilot","configured":false,"endpoint":{"kind":"fixed"},"needsModelIds":false,
                     "signIn":{"oauthMethods":[{"label":"Login with GitHub (device)","flow":"device_code"},{"label":"Login with GitHub","flow":"link"},{"label":" padded","flow":"link"}]}}]}
                    """.trimIndent()
                ).toRuntimeAuthProvidersResult()
            ).providers.single()
        assertEquals(
            listOf(
                RuntimeAuthOAuthMethod("Login with GitHub (device)", RuntimeAuthProviderOAuthFlow.DeviceCode),
                RuntimeAuthOAuthMethod("Login with GitHub", RuntimeAuthProviderOAuthFlow.Link),
            ),
            opencode.oauthMethods,
        )
        assertNull(
            (Json.parseToJsonElement("""{"kind":"logged_in","providers":[{"id":"openai","label":"OpenAI","method":"oauth"}]}""").toRuntimeAuthStatus() as RuntimeAuthStatus.LoggedIn)
                .providers.single().subscription,
        )
        assertEquals(RuntimeAuthRuntime.Opencode, RuntimeAuthRuntime.forRaftRuntime("opencode"))
        assertFalse(RuntimeAuthRuntime.Opencode.literalApiKeyFits("{env:OPENAI_API_KEY}"))
        assertTrue(RuntimeAuthRuntime.Opencode.literalApiKeyFits("!sk-1"))
        assertEquals(RuntimeAuthLogoutResult.Failed("busy"), Json.parseToJsonElement("""{"kind":"failed","reason":"busy"}""").toRuntimeAuthLogoutResult())
        assertEquals(RuntimeAuthProviderConnectResult.Busy, Json.parseToJsonElement("""{"kind":"busy"}""").toRuntimeAuthProviderConnectResult())
        assertFalse(isPiLiteralApiKey("!op read x"))
        assertFalse(isPiLiteralApiKey("\$KEY"))
        assertTrue(isPiLiteralApiKey("sk-1234"))
    }

    @Test
    fun qwenProvidersParseGroupsEndpointsAndModelRequirements() {
        val result =
            Json.parseToJsonElement(
                """
                {"kind":"listed","providers":[
                  {"id":"bailian","label":"Alibaba Cloud Model Studio","description":"DashScope API key",
                   "group":{"id":"alibaba","label":"Alibaba Cloud"},"configured":true,
                   "endpoint":{"kind":"choice","options":[
                     {"id":"cn","label":"China (Beijing)","url":"https://dashscope.aliyuncs.com/compatible-mode/v1"},
                     {"id":"intl","label":"International (Singapore)","url":"https://dashscope-intl.aliyuncs.com/compatible-mode/v1"}
                   ]},"needsModelIds":false},
                  {"id":"openrouter","label":"OpenRouter","configured":false,
                   "endpoint":{"kind":"fixed"},"needsModelIds":false},
                  {"id":"custom-openai","label":"OpenAI-compatible","group":{"id":"custom"},"configured":false,
                   "endpoint":{"kind":"custom","placeholder":"https://api.example.com/v1"},"needsModelIds":true}
                ]}
                """.trimIndent()
            ).toRuntimeAuthProvidersResult()
        val listed = assertIs<RuntimeAuthProvidersResult.Listed>(result)
        assertEquals(3, listed.providers.size)
        assertEquals(
            RuntimeAuthProvider(
                id = "bailian",
                label = "Alibaba Cloud Model Studio",
                description = "DashScope API key",
                group = RuntimeAuthProviderGroup("alibaba", "Alibaba Cloud"),
                configured = true,
                endpoint =
                    RuntimeAuthProviderEndpoint.Choice(
                        listOf(
                            RuntimeAuthProviderEndpointOption("cn", "China (Beijing)", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
                            RuntimeAuthProviderEndpointOption("intl", "International (Singapore)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"),
                        )
                    ),
                needsModelIds = false,
            ),
            listed.providers[0],
        )
        assertEquals(RuntimeAuthProviderEndpoint.Fixed, listed.providers[1].endpoint)
        assertNull(listed.providers[1].group)
        assertEquals(RuntimeAuthProviderGroup("custom", null), listed.providers[2].group)
        assertEquals(RuntimeAuthProviderEndpoint.Custom("https://api.example.com/v1"), listed.providers[2].endpoint)
        assertTrue(listed.providers[2].needsModelIds)

        // Invalid choice endpoints are rejected.
        assertNull(
            Json.parseToJsonElement(
                """{"kind":"listed","providers":[{"id":"x","label":"X","endpoint":{"kind":"choice","options":[]}}]}"""
            ).toRuntimeAuthProvidersResult(),
            "empty choice options",
        )
        assertNull(
            Json.parseToJsonElement(
                """{"kind":"listed","providers":[{"id":"x","label":"X","endpoint":{"kind":"choice","options":[{"id":"a","label":"A","url":"http://insecure.example.com"}]}}]}"""
            ).toRuntimeAuthProvidersResult(),
            "non-https choice option URL",
        )
        val eleven = (1..11).joinToString(",") { """{"id":"o$it","label":"Opt $it","url":"https://e$it.example.com"}""" }
        assertNull(
            Json.parseToJsonElement(
                """{"kind":"listed","providers":[{"id":"x","label":"X","endpoint":{"kind":"choice","options":[$eleven]}}]}"""
            ).toRuntimeAuthProvidersResult(),
            "over 10 choice options",
        )
    }

    @Test
    fun connectRuntimeProviderSerializesOnlyPresentFields() = runPortableCoroutineTest<Unit> {
        val api = RecordingRuntimeAuthApi(answer = HomeNetworkResponse(200, """{"result":{"kind":"connected"}}"""))
        val client = RaftComputersApiClient(api)
        assertEquals(
            RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected),
            client.connectRuntimeProvider(ServerId("s1"), "m1", RuntimeAuthRuntime.Pi, "openai", "sk-pi"),
        )
        assertEquals(
            RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected),
            client.connectRuntimeProvider(
                ServerId("s1"),
                "m1",
                RuntimeAuthRuntime.Qwen,
                "bailian",
                "sk-qwen",
                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            ),
        )
        assertEquals(
            RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected),
            client.connectRuntimeProvider(
                ServerId("s1"),
                "m1",
                RuntimeAuthRuntime.Qwen,
                "custom-openai",
                "sk-custom",
                baseUrl = "https://api.example.com/v1",
                modelIds = listOf("qwen3-coder"),
            ),
        )
        assertEquals(3, api.calls.size)
        assertEquals(setOf("providerId", "apiKey"), api.calls[0].third.keys)
        assertEquals(setOf("providerId", "apiKey", "baseUrl"), api.calls[1].third.keys)
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", api.calls[1].third["baseUrl"]?.jsonPrimitive?.content)
        assertEquals(setOf("providerId", "apiKey", "baseUrl", "modelIds"), api.calls[2].third.keys)
        assertEquals("""["qwen3-coder"]""", api.calls[2].third["modelIds"].toString())
    }

    @Test
    fun requestsGoToTheRoutesWithOnlyTheFieldsTheRuntimeTakes() = runPortableCoroutineTest<Unit> {
        val api = RecordingRuntimeAuthApi()
        val client = RaftComputersApiClient(api)
        val started = client.startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Codex)
        assertEquals(RuntimeAuthCall.Done("rtl_abcdefghijklmnop12"), started)
        client.startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Kimi, region = RuntimeAuthLoginRegion.Global)
        client.startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Pi, providerId = "openai-codex")
        client.logoutRuntime(ServerId("s1"), "m1", RuntimeAuthRuntime.Grok)
        client.startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Opencode, providerId = "github-copilot", oauthMethod = "Login with GitHub (device)")
        // The server refuses a `region` or `providerId` that is present, even null, where the runtime takes none.
        assertEquals(
            listOf(
                Triple("login", "codex", emptyMap()),
                Triple("login", "kimi", mapOf("region" to "global")),
                Triple("login", "pi", mapOf("providerId" to "openai-codex")),
                // Sign-out may outlive the edge's 30 s: it always asks for a machine operation (slock #14843).
                Triple("logout", "grok", mapOf("respondAsync" to "true")),
                Triple("login", "opencode", mapOf("providerId" to "github-copilot", "oauthMethod" to "Login with GitHub (device)")),
            ),
            api.calls.map { (route, runtime, body) -> Triple(route, runtime, body.mapValues { it.value.jsonPrimitive.content }) },
        )
    }

    @Test
    fun aRefusalKeepsItsStatusCodeAndTraceId() = runPortableCoroutineTest<Unit> {
        val api =
            RecordingRuntimeAuthApi(
                answer =
                    HomeNetworkResponse(
                        409,
                        null,
                        errorBodyText = """{"error":"A sign-in for this runtime is already running on this Computer.","code":"login_in_progress"}""",
                        responseHeaders = mapOf("X-Trace-Id" to listOf("0123456789abcdef0123456789abcdef")),
                    ),
            )
        val refused = assertIs<RuntimeAuthCall.Refused>(RaftComputersApiClient(api).startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Claude))
        assertEquals(
            RuntimeAuthRequestError(
                409,
                "login_in_progress",
                "0123456789abcdef0123456789abcdef",
                "A sign-in for this runtime is already running on this Computer.",
            ),
            refused.error,
        )
        // A 200 without a login id that checks out is no login.
        val malformed = RaftComputersApiClient(RecordingRuntimeAuthApi(answer = HomeNetworkResponse(200, """{"loginId":"nope"}""")))
        assertEquals("malformed_response", assertIs<RuntimeAuthCall.Refused>(malformed.startRuntimeLogin(ServerId("s1"), "m1", RuntimeAuthRuntime.Claude)).error.code)
    }

    /** The store sends a sign-in's cancel from its own scope, so a caller that is going away can ask for it. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun aDetachedCancelIsSentFromTheStoresScope() = kotlinx.coroutines.test.runTest {
        val api = RecordingRuntimeAuthApi()
        val owner = SharedComputersOwner(environmentId = "https://api.example", accountId = "u1", sessionGeneration = "g1")
        val store = SharedRuntimeAccountUsageStore(RaftComputersApiClient(api), currentIdentity = { owner }, detachedScope = backgroundScope)
        store.cancelRuntimeLoginDetached(owner, "s1", "m1", RuntimeAuthRuntime.Claude, "rtl_abcdefghijklmnop12")
        testScheduler.runCurrent()
        assertEquals(listOf("cancel" to "claude"), api.calls.map { (route, runtime, _) -> route to runtime })
    }

    @Test
    fun realtimePushesMapToTheirEvents() {
        assertTrue(RealtimeSocketEvents.RuntimeAuthLoginEvent in RealtimeSocketEvents.ServerWireEvents)
        assertTrue(RealtimeSocketEvents.RuntimeAuthLoginResult in RealtimeSocketEvents.ServerWireEvents)
        assertTrue(RealtimeSocketEvents.MachineRuntimeAuthUpdated in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(RuntimeAuthUpdated("m1"), mapper.map("machine:runtime_auth:updated", """{"machineId":"m1"}"""))
        assertEquals(
            RuntimeAuthLoginEventPushed("s1", "m1", "codex", LOGIN_ID, RuntimeAuthLoginStep.DeviceCode("ABCD-1234", "https://auth.openai.com/codex/device")),
            mapper.map(
                "runtime_auth:login:event",
                """{"serverId":"s1","machineId":"m1","runtime":"codex","loginId":"$LOGIN_ID","event":{"kind":"device_code","userCode":"ABCD-1234","verificationUri":"https://auth.openai.com/codex/device"}}""",
            ),
        )
        assertEquals(
            RuntimeAuthLoginResultPushed("s1", "m1", "claude", LOGIN_ID, RuntimeAuthLoginOutcome.Cancelled),
            mapper.map("runtime_auth:login:result", """{"serverId":"s1","machineId":"m1","runtime":"claude","loginId":"$LOGIN_ID","result":{"kind":"cancelled"}}"""),
        )
        assertNull(
            mapper.map("runtime_auth:login:result", """{"serverId":"s1","machineId":"m1","runtime":"claude","loginId":"not-a-login","result":{"kind":"cancelled"}}"""),
            "a login id that does not check out",
        )
        assertNull(mapper.map("runtime_auth:login:event", """{"serverId":"s1","machineId":"m1","runtime":"cursor","loginId":"$LOGIN_ID","event":{"kind":"info","message":"x"}}"""))
    }

    /** Records each runtime-auth request's route, runtime and parsed body. */
    private class RecordingRuntimeAuthApi(
        private val answer: HomeNetworkResponse = HomeNetworkResponse(200, """{"loginId":"rtl_abcdefghijklmnop12","result":{"kind":"logged_out"}}"""),
    ) : RaftComputersApi {
        val calls = mutableListOf<Triple<String, String, JsonObject>>()

        override suspend fun startRuntimeLogin(serverId: ServerId, machineId: String, runtime: String, body: String): HomeNetworkResponse {
            calls += Triple("login", runtime, Json.parseToJsonElement(body).jsonObject)
            return answer
        }

        override suspend fun cancelRuntimeLogin(serverId: ServerId, machineId: String, runtime: String, loginId: String): HomeNetworkResponse {
            calls += Triple("cancel", runtime, JsonObject(emptyMap()))
            return HomeNetworkResponse(202, """{"accepted":true}""")
        }

        override suspend fun logoutRuntime(serverId: ServerId, machineId: String, runtime: String, body: String): HomeNetworkResponse {
            calls += Triple("logout", runtime, Json.parseToJsonElement(body).jsonObject)
            return answer
        }

        override suspend fun connectRuntimeProvider(serverId: ServerId, machineId: String, runtime: String, body: String): HomeNetworkResponse {
            calls += Triple("connect-provider", runtime, Json.parseToJsonElement(body).jsonObject)
            return answer
        }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unused")
    }

    private companion object {
        const val LOGIN_ID = "rtl_abcdefghijklmnop12"
    }
}
