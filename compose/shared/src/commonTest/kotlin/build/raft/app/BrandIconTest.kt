package build.raft.app

import androidx.compose.ui.graphics.Color
import build.raft.app.data.AgentUsageView
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.ComputerRuntimeModelsSummary
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ExistingAgentRuntimeOptions
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.HostedAgentModelView
import build.raft.app.data.HostedRuntimeModels
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.RaftAgentsNetworkApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RaftComputersNetworkApi
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RuntimeCatalogSource
import build.raft.app.data.ServerRuntimeCatalogCache
import build.raft.app.data.SharedCreateAgentRuntimeCatalog
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.decodeAgentUsageResponse
import build.raft.app.data.decodeServerModelLabelCatalog
import build.raft.app.data.decodeServerRuntimeCatalog
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Choices
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Field
import build.raft.app.data.runtimeform.v2.RuntimeFormV2FieldKind
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Option
import build.raft.app.data.runtimeform.v2.RuntimeFormV2UnavailableOption
import build.raft.app.data.runtimeform.v2.parseRuntimeFormV2Source
import build.raft.app.data.runtimeform.v2.runtimeFormV2Choices
import build.raft.app.data.runtimeform.v2.toBrandIcon
import build.raft.app.data.summarizeAgentUsage
import build.raft.app.model.BrandIcon
import build.raft.app.model.MemberId
import build.raft.app.model.RUNTIMES
import build.raft.app.model.ServerId
import build.raft.app.model.decodeBrandIcon
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrandIconTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val cognitionIcon =
        BrandIcon(
            lightUrl = "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
            darkUrl = "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
            version = "3f9a1b2c4d5e",
            tintable = true,
        )

    private val multicolorIcon =
        BrandIcon(
            lightUrl = "/api/brand-icons/google/abcdef123456/light.svg",
            darkUrl = "/api/brand-icons/google/abcdef123456/dark.svg",
            version = "abcdef123456",
            tintable = false,
        )

    @Test
    fun resolveUrlHandlesApiSuffixTrailingSlashesSubpathsAndAbsoluteUrls() {
        assertEquals(
            "https://api.raft.build/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
            cognitionIcon.resolveUrl("https://api.raft.build/api/", isDark = false),
        )
        assertEquals(
            "https://api.raft.build/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
            cognitionIcon.resolveUrl("https://api.raft.build/api", isDark = true),
        )
        assertEquals(
            "https://api.raft.build/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
            cognitionIcon.resolveUrl("https://api.raft.build", isDark = false),
        )
        assertEquals(
            "https://api.raft.build/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
            cognitionIcon.resolveUrl("https://api.raft.build/", isDark = true),
        )
        assertEquals(
            "https://selfhosted.example.com/raft/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
            cognitionIcon.resolveUrl("https://selfhosted.example.com/raft/api/", isDark = false),
        )
        assertEquals(
            "http://localhost:3001/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
            cognitionIcon.resolveUrl("http://localhost:3001/api", isDark = true),
        )
        val absolute =
            BrandIcon(
                lightUrl = "https://cdn.raft.build/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                darkUrl = "https://cdn.raft.build/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                version = "3f9a1b2c4d5e",
                tintable = true,
            )
        assertEquals(
            "https://cdn.raft.build/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
            absolute.resolveUrl("", isDark = false),
        )
        assertEquals(
            "https://cdn.raft.build/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
            absolute.resolveUrl("not-a-url", isDark = true),
        )
        // Relative URL requires a valid http(s) apiBaseUrl.
        assertNull(cognitionIcon.resolveUrl("", isDark = false))
        assertNull(cognitionIcon.resolveUrl("ftp://api.raft.build/api", isDark = false))
        // Reject unsafe or blank icon URLs.
        assertNull(BrandIcon("", "/api/brand-icons/a/1/dark.svg", "1").resolveUrl("https://api.raft.build/api/", isDark = false))
        assertNull(BrandIcon("//evil.example/a.svg", "/api/brand-icons/a/1/dark.svg", "1").resolveUrl("https://api.raft.build/api/", isDark = false))
        assertNull(BrandIcon("http://insecure.example/a.svg", "/api/brand-icons/a/1/dark.svg", "1").resolveUrl("https://api.raft.build/api/", isDark = false))
        assertNull(BrandIcon("javascript:alert(1)", "/api/brand-icons/a/1/dark.svg", "1").resolveUrl("https://api.raft.build/api/", isDark = false))
    }

    @Test
    fun decodeBrandIconHandlesValidDefaultsAndMalformedPayloads() {
        val full =
            decodeBrandIcon(
                json.parseToJsonElement(
                    """{"lightUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg","darkUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg","version":"3f9a1b2c4d5e","tintable":false,"futureField":"ignored"}"""
                )
            )
        assertEquals(cognitionIcon.copy(tintable = false), full)

        val defaultTintable =
            decodeBrandIcon(
                json.parseToJsonElement(
                    """{"lightUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg","darkUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg","version":"3f9a1b2c4d5e"}"""
                )
            )
        assertEquals(cognitionIcon.copy(tintable = true), defaultTintable)

        val malformedSamples =
            listOf(
                "null",
                "\"string\"",
                "[]",
                "{}",
                """{"lightUrl":"","darkUrl":"/api/brand-icons/a/1/dark.svg","version":"1"}""",
                """{"lightUrl":"/api/brand-icons/a/1/light.svg","darkUrl":"   ","version":"1"}""",
                """{"lightUrl":"/api/brand-icons/a/1/light.svg","darkUrl":"/api/brand-icons/a/1/dark.svg","version":""}""",
                """{"lightUrl":"//evil.example/a.svg","darkUrl":"/api/brand-icons/a/1/dark.svg","version":"1"}""",
                """{"lightUrl":"/api/brand-icons/a/1/light.svg","darkUrl":"/api/brand-icons/a/1/dark.svg","version":"1","tintable":"true"}""",
            )
        for (raw in malformedSamples) {
            assertNull(decodeBrandIcon(json.parseToJsonElement(raw)), "expected null for $raw")
        }
    }

    @Test
    fun serverRuntimeCatalogParsesAndCachesRuntimeAndModelIcons() {
        val body =
            """
            {
              "catalogVersion": 2,
              "runtimes": [
                {
                  "id": "devin",
                  "displayName": "Devin CLI",
                  "abbreviation": "DV",
                  "binary": "devin",
                  "supported": true,
                  "experimental": true,
                  "deprecated": false,
                  "oarOnly": true,
                  "icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  },
                  "models": [
                    {
                      "id": "swe-1.5",
                      "label": "SWE 1.5",
                      "icon": {
                        "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                        "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                        "version": "3f9a1b2c4d5e",
                        "tintable": true
                      }
                    },
                    {
                      "id": "gemini-2.5",
                      "label": "Gemini 2.5",
                      "icon": {
                        "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                        "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                        "version": "abcdef123456",
                        "tintable": false
                      }
                    },
                    { "id": "default", "label": "Default" },
                    { "id": "bad-icon-model", "label": "Bad Icon", "icon": "malformed" }
                  ],
                  "modelsSource": "fallback",
                  "forms": [{ "kind": "v2" }]
                },
                {
                  "id": "bottega",
                  "displayName": "Bottega",
                  "supported": true,
                  "icon": { "lightUrl": "", "darkUrl": "", "version": "" },
                  "models": [],
                  "modelsSource": "fallback",
                  "forms": [{ "kind": "v2" }]
                }
              ]
            }
            """.trimIndent()

        val decoded = assertNotNull(decodeServerRuntimeCatalog(body, RuntimeCatalogSource.Server))
        val devin = assertNotNull(decoded.entry("devin"))
        assertEquals(cognitionIcon, devin.icon)
        assertEquals(cognitionIcon, devin.models.first { it.id == "swe-1.5" }.icon)
        assertEquals(multicolorIcon, devin.models.first { it.id == "gemini-2.5" }.icon)
        assertNull(devin.models.first { it.id == "default" }.icon)
        assertNull(devin.models.first { it.id == "bad-icon-model" }.icon)
        val bottega = assertNotNull(decoded.entry("bottega"))
        assertNull(bottega.icon)

        // Cache preserves icons through raw JSON round-trip.
        val cache = ServerRuntimeCatalogCache(MapPreferenceStore())
        cache.write("prod|u1", "s1", body)
        val cached = assertNotNull(cache.read("prod|u1", "s1"))
        assertEquals(cognitionIcon, cached.entry("devin")?.icon)
        assertEquals(multicolorIcon, cached.entry("devin")?.models?.first { it.id == "gemini-2.5" }?.icon)
    }

    @Test
    fun runtimeOptionsAndRuntimeModelsAndHostedModelsParseIconsSafely() = runPortableCoroutineTest {
        val runtimeOptionsBody =
            """
            {
              "context": "new_agent",
              "machineId": "m-1",
              "options": [
                {
                  "runtimeId": "devin",
                  "capabilityStatus": "available",
                  "admissionStatus": "available_for_new",
                  "admissionReason": null,
                  "current": false,
                  "availableForNew": true,
                  "manageableForCurrentAgent": true,
                  "canSelectInThisContext": true,
                  "runtimeFormV2": { "protocolVersion": 2 },
                  "icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  }
                },
                {
                  "runtimeId": "codex",
                  "capabilityStatus": "available",
                  "admissionStatus": "available_for_new",
                  "admissionReason": null,
                  "current": false,
                  "availableForNew": true,
                  "manageableForCurrentAgent": true,
                  "canSelectInThisContext": true,
                  "icon": "not-an-object"
                }
              ]
            }
            """.trimIndent()

        val existingAgentOptionsBody =
            """
            {
              "context": "existing_agent",
              "machineId": "m-1",
              "options": [
                {
                  "runtimeId": "devin",
                  "capabilityStatus": "available",
                  "admissionStatus": "available_for_new",
                  "admissionReason": null,
                  "current": true,
                  "availableForNew": true,
                  "manageableForCurrentAgent": true,
                  "canSelectInThisContext": true,
                  "icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  }
                }
              ]
            }
            """.trimIndent()

        val runtimeModelsBody =
            """
            {
              "models": [
                {
                  "id": "swe-1.5",
                  "label": "SWE 1.5",
                  "icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  }
                },
                { "id": "custom-model", "label": "Custom", "icon": { "lightUrl": "", "darkUrl": "", "version": "x" } }
              ],
              "default": "swe-1.5"
            }
            """.trimIndent()

        val hostedModelsBody =
            """
            {
              "models": [
                {
                  "id": "gemini-2.5",
                  "label": "Gemini 2.5",
                  "icon": {
                    "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                    "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                    "version": "abcdef123456",
                    "tintable": false
                  }
                },
                { "id": "unmatched", "label": "Unmatched" }
              ],
              "default": "gemini-2.5",
              "defaultLabel": "Gemini 2.5"
            }
            """.trimIndent()

        val hostedAgentModelBody =
            """
            {
              "models": [
                {
                  "id": "gemini-2.5",
                  "label": "Gemini 2.5",
                  "icon": {
                    "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                    "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                    "version": "abcdef123456",
                    "tintable": false
                  }
                }
              ],
              "defaultLabel": "Gemini 2.5",
              "model": "gemini-2.5",
              "label": "Gemini 2.5",
              "source": "chosen",
              "modelIcon": {
                "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                "version": "abcdef123456",
                "tintable": false
              }
            }
            """.trimIndent()

        val fakeNetwork =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    when {
                        path.endsWith("/runtime-options") && path.startsWith("servers/") ->
                            HomeNetworkResponse(code = 200, bodyText = runtimeOptionsBody)
                        path.endsWith("/runtime-options") && path.startsWith("agents/") ->
                            HomeNetworkResponse(code = 200, bodyText = existingAgentOptionsBody)
                        path.contains("/runtime-models/") ->
                            HomeNetworkResponse(code = 200, bodyText = runtimeModelsBody)
                        path.startsWith("agent-runtime-providers/") && path.endsWith("/models") ->
                            HomeNetworkResponse(code = 200, bodyText = hostedModelsBody)
                        path.endsWith("/hosted-runtime/model") ->
                            HomeNetworkResponse(code = 200, bodyText = hostedAgentModelBody)
                        else -> HomeNetworkResponse(code = 404, bodyText = "{}")
                    }
            }

        val computers = RaftComputersApiClient(RaftComputersNetworkApi(fakeNetwork))
        val agents = RaftAgentsApiClient(RaftAgentsNetworkApi(fakeNetwork))
        val serverId = ServerId("s-1")

        val optionsCatalog = assertIs<DataResult.Content<SharedCreateAgentRuntimeCatalog>>(computers.runtimeOptions(serverId, "m-1")).data
        assertEquals(cognitionIcon, optionsCatalog.options.first { it.runtimeId == "devin" }.icon)
        assertNull(optionsCatalog.options.first { it.runtimeId == "codex" }.icon)

        val existing = assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(computers.agentRuntimeOptions(serverId, "a-1")).data
        assertEquals(cognitionIcon, existing.options.single().icon)

        val models = assertIs<DataResult.Content<ComputerRuntimeModelsSummary>>(computers.runtimeModels(serverId, "m-1", "devin")).data
        assertEquals(cognitionIcon, models.models.first { it.id == "swe-1.5" }.icon)
        assertNull(models.models.first { it.id == "custom-model" }.icon)

        val hosted = assertIs<DataResult.Content<HostedRuntimeModels>>(computers.agentRuntimeProviderModels(serverId, "antiproton")).data
        assertEquals(multicolorIcon, hosted.models.first { it.id == "gemini-2.5" }.icon)
        assertNull(hosted.models.first { it.id == "unmatched" }.icon)

        val hostedAgent = assertIs<DataResult.Content<HostedAgentModelView>>(agents.agentHostedRuntimeModel(MemberId("a-1"))).data
        assertEquals(multicolorIcon, hostedAgent.icon)
        assertEquals(multicolorIcon, hostedAgent.models.single().icon)

        // Verify RuntimePickerRow carries runtime-options icon over to picker rows.
        val pickerRows =
            runtimePickerRows(
                catalog = BundledRuntimeCatalog,
                machineRuntimeIds = listOf("devin", "codex"),
                selectedRuntimeId = "devin",
                showAll = false,
                options = optionsCatalog.options,
            )
        assertEquals(cognitionIcon, pickerRows.rows.first { it.id == "devin" }.icon)
        assertNull(pickerRows.rows.first { it.id == "codex" }.icon)
    }

    @Test
    fun runtimeFormV2OptionSourcesParseAndPreserveIcons() {
        val rawSource =
            """
            {
              "sourceId": "models",
              "kind": "select",
              "pointer": "/model",
              "defaultValue": "swe-1.5",
              "options": [
                {
                  "value": "swe-1.5",
                  "label": "SWE 1.5",
                  "icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  }
                },
                { "value": "default", "label": "Default" },
                { "value": "broken", "label": "Broken", "icon": 42 }
              ],
              "unavailableOptions": [
                {
                  "value": "gemini-2.5",
                  "label": "Gemini 2.5",
                  "reason": "Plan required",
                  "icon": {
                    "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                    "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                    "version": "abcdef123456",
                    "tintable": false
                  }
                }
              ]
            }
            """.trimIndent()

        val source = assertNotNull(parseRuntimeFormV2Source(json.parseToJsonElement(rawSource)))
        assertEquals(cognitionIcon, source.options?.first { it.value == "swe-1.5" }?.icon)
        assertNull(source.options?.first { it.value == "default" }?.icon)
        assertNull(source.options?.first { it.value == "broken" }?.icon)
        assertEquals(multicolorIcon, source.unavailableOptions.single().icon)

        val field =
            RuntimeFormV2Field(
                key = "model",
                kind = RuntimeFormV2FieldKind.Select,
                required = true,
                advanced = false,
                label = "Model",
                optionSourceId = "models",
            )
        val choices = assertIs<RuntimeFormV2Choices.Select>(runtimeFormV2Choices(field, mapOf("models" to source), emptyMap()))
        assertEquals(cognitionIcon, choices.options.first { it.value == "swe-1.5" }.icon)

        // Generated contract DTOs also decode optional RuntimeFormV2BrandIcon cleanly and map to BrandIcon.
        val wireOpt =
            json.decodeFromString<RuntimeFormV2Option>(
                """{"value":"swe-1.5","label":"SWE 1.5","icon":{"lightUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg","darkUrl":"/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg","version":"3f9a1b2c4d5e","tintable":true}}"""
            )
        assertEquals(cognitionIcon, wireOpt.icon?.toBrandIcon())
        val wireUnavailable =
            json.decodeFromString<RuntimeFormV2UnavailableOption>(
                """{"value":"gemini-2.5","label":"Gemini 2.5","icon":{"lightUrl":"/api/brand-icons/google/abcdef123456/light.svg","darkUrl":"/api/brand-icons/google/abcdef123456/dark.svg","version":"abcdef123456","tintable":false}}"""
            )
        assertEquals(multicolorIcon, wireUnavailable.icon?.toBrandIcon())

        // Dependent select option source (`optionsByValue`) also preserves icons.
        val dependentRaw =
            """
            {
              "sourceId": "modelsByProvider",
              "kind": "dependent_select",
              "pointer": "/model",
              "dependsOn": "/provider",
              "optionsByValue": {
                "google": [
                  {
                    "value": "gemini-2.5",
                    "label": "Gemini 2.5",
                    "icon": {
                      "lightUrl": "/api/brand-icons/google/abcdef123456/light.svg",
                      "darkUrl": "/api/brand-icons/google/abcdef123456/dark.svg",
                      "version": "abcdef123456",
                      "tintable": false
                    }
                  }
                ]
              }
            }
            """.trimIndent()
        val dependentSource = assertNotNull(parseRuntimeFormV2Source(json.parseToJsonElement(dependentRaw)))
        assertEquals(multicolorIcon, dependentSource.optionsByValue?.get("google")?.single()?.icon)
    }

    @Test
    fun modelLabelCatalogAndAgentUsageParseIconsSafely() {
        val catalogBody =
            """
            {
              "machines": {
                "m-1": {
                  "runtimes": {
                    "devin": {
                      "models": [
                        {
                          "id": "swe-1.5",
                          "label": "SWE 1.5",
                          "icon": {
                            "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                            "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                            "version": "3f9a1b2c4d5e",
                            "tintable": true
                          }
                        },
                        { "id": "custom", "label": "Custom", "icon": "bad" }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        val catalog = assertNotNull(decodeServerModelLabelCatalog(catalogBody))
        assertEquals("SWE 1.5", catalog.label("m-1", "devin", "swe-1.5"))
        assertEquals(cognitionIcon, catalog.icon("m-1", "devin", "swe-1.5"))
        assertEquals("Custom", catalog.label("m-1", "devin", "custom"))
        assertNull(catalog.icon("m-1", "devin", "custom"))

        val usageBody =
            """
            {
              "from": "2026-12-01",
              "to": "2026-12-07",
              "as_of": "2026-12-07T12:00:00Z",
              "visible_agents": 1,
              "agents": [{ "agent_id": "a-1", "usage_reported": true, "computer_reports_usage": true }],
              "rows": [
                {
                  "day": "2026-12-07",
                  "agent_id": "a-1",
                  "runtime": "devin",
                  "model": "swe-1.5",
                  "input_new": 100,
                  "output": 50,
                  "turns": 2,
                  "model_icon": {
                    "lightUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg",
                    "darkUrl": "/api/brand-icons/cognition/3f9a1b2c4d5e/dark.svg",
                    "version": "3f9a1b2c4d5e",
                    "tintable": true
                  }
                },
                {
                  "day": "2026-12-07",
                  "agent_id": "a-1",
                  "runtime": "codex",
                  "model": "unknown-model",
                  "input_new": 10,
                  "output": 5,
                  "turns": 1,
                  "model_icon": null
                }
              ],
              "context": []
            }
            """.trimIndent()
        val usage = assertNotNull(decodeAgentUsageResponse(usageBody))
        assertEquals(cognitionIcon, usage.rows.first().icon)
        assertNull(usage.rows.last().icon)
        val summary = assertIs<build.raft.app.data.AgentUsageSummary.Ready>(
            summarizeAgentUsage(usage, "a-1", AgentUsageView(), withCacheReads = false)
        )
        assertEquals(cognitionIcon, summary.figures.models.first { it.model == "swe-1.5" }.icon)
        assertNull(summary.figures.models.first { it.model == "unknown-model" }.icon)
    }

    @Test
    fun brandIconPresentationStateMachineAndTinting() {
        val url = "https://api.raft.build/api/brand-icons/cognition/3f9a1b2c4d5e/light.svg"
        assertEquals(RaftBrandIconLoadState.None, initialRaftBrandIconLoadState(null))
        assertEquals(RaftBrandIconLoadState.None, initialRaftBrandIconLoadState("   "))
        assertEquals(RaftBrandIconPresentation.Fallback, raftBrandIconPresentation(null, RaftBrandIconLoadState.None))

        val loading = initialRaftBrandIconLoadState(url)
        assertEquals(RaftBrandIconLoadState.Loading, loading)
        assertEquals(RaftBrandIconPresentation.FallbackWhileLoading, raftBrandIconPresentation(url, loading))

        val loaded = reduceRaftBrandIconLoadState(url, RaftBrandIconPainterEvent.Success)
        assertEquals(RaftBrandIconLoadState.Loaded, loaded)
        assertEquals(RaftBrandIconPresentation.ServerIcon, raftBrandIconPresentation(url, loaded))

        val failed = reduceRaftBrandIconLoadState(url, RaftBrandIconPainterEvent.Error)
        assertEquals(RaftBrandIconLoadState.Failed, failed)
        assertEquals(RaftBrandIconPresentation.Fallback, raftBrandIconPresentation(url, failed))

        // Tintable icons get ColorFilter.tint; non-tintable multi-color SVGs get no ColorFilter.
        assertNotNull(raftBrandIconColorFilter(cognitionIcon, Color.Black))
        assertNull(raftBrandIconColorFilter(multicolorIcon, Color.Black))

        // Cache key differentiates light vs dark variants even when version matches.
        val lightKey = raftBrandIconCacheKey(cognitionIcon, isDark = false)
        val darkKey = raftBrandIconCacheKey(cognitionIcon, isDark = true)
        assertTrue(lightKey != darkKey)
        assertTrue(cognitionIcon.version in lightKey)
        assertTrue(cognitionIcon.version in darkKey)
    }

    @Test
    fun bundledRuntimeCatalogIncludesDevinWhileKeepingOtherFlagGatedRuntimesExcluded() {
        val devin = assertNotNull(BundledRuntimeCatalog.entry("devin"))
        assertEquals("Devin CLI", devin.displayName)
        assertEquals("DV", devin.abbreviation)
        assertFalse(RUNTIMES.single { it.id == "devin" }.flagGated)

        for (gatedId in listOf("bottega", "muse", "minimax-code")) {
            assertNull(BundledRuntimeCatalog.entry(gatedId), "$gatedId must remain excluded from BundledRuntimeCatalog")
            assertTrue(RUNTIMES.single { it.id == gatedId }.flagGated, "$gatedId must remain flagGated")
        }
    }

    private class MapPreferenceStore : SharedPreferenceStore {
        private val data = mutableMapOf<String, String>()

        override fun getString(key: String): String? = data[key]

        override fun putString(key: String, value: String?) {
            if (value == null) data.remove(key) else data[key] = value
        }
    }
}
