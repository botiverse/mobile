package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MCP_ACCOUNT_EXISTS_CODE
import build.raft.app.data.MCP_ACCOUNT_MODEL_OFF_CODE
import build.raft.app.data.MCP_AGENT_NOT_FOUND_CODE
import build.raft.app.data.MCP_APP_COMPLETION_UNAVAILABLE_CODE
import build.raft.app.data.MCP_EXCLUSION_FORBIDDEN_CODE
import build.raft.app.data.MCP_EXCLUSION_NOT_FOUND_CODE
import build.raft.app.data.MCP_LEGACY_WRITE_RETIRED_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAccountOption
import build.raft.app.data.McpAgentAccountBlock
import build.raft.app.data.McpAgentAccountChoice
import build.raft.app.data.McpAgentAccountStep
import build.raft.app.data.McpAgentAppRowState
import build.raft.app.data.McpAgentConnectionMode
import build.raft.app.data.McpAgentConnectionStatus
import build.raft.app.data.McpAgentGrantKind
import build.raft.app.data.McpAppErrorCode
import build.raft.app.data.McpConnectionAuthKind
import build.raft.app.data.McpConnectionAuthorizationApp
import build.raft.app.data.McpConnectionAuthorizationOptions
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpConnectionBinding
import build.raft.app.data.McpConnectionCandidate
import build.raft.app.data.McpConnectionStatus
import build.raft.app.data.McpConnectionViewerRole
import build.raft.app.data.McpCurrentAccountSummary
import build.raft.app.data.McpExclusionSetBy
import build.raft.app.data.McpModelAgentApp
import build.raft.app.data.McpModelAgentAppStatus
import build.raft.app.data.McpModelAgentUses
import build.raft.app.data.McpModelAppProfile
import build.raft.app.data.McpModelGivenAgentBlock
import build.raft.app.data.McpNotGiven
import build.raft.app.data.McpPersonalAccountOptions
import build.raft.app.data.McpSharedAccountOption
import build.raft.app.data.McpSharedAccountOptions
import build.raft.app.data.RaftManagedMcpConnectApi
import build.raft.app.data.RaftManagedMcpConnectApiClient
import build.raft.app.data.ScreenError
import build.raft.app.data.buildMcpAgentAssignmentBody
import build.raft.app.data.isMcpAccountExists
import build.raft.app.data.isMcpAccountModelOff
import build.raft.app.data.isMcpExclusionStale
import build.raft.app.data.isMcpLegacyWriteRetired
import build.raft.app.data.isMcpSharedAccountConflict
import build.raft.app.data.mcpAgentAccountAfterSignIn
import build.raft.app.data.mcpAgentAccountBlock
import build.raft.app.data.mcpAgentAccountModel
import build.raft.app.data.mcpAgentAccountSteps
import build.raft.app.data.mcpAgentLegacyConnectionInitialChoice
import build.raft.app.data.mcpAppErrorCode
import build.raft.app.data.mcpModelConnectKinds
import build.raft.app.data.mcpModelGivenAgentBlock
import build.raft.app.data.parseMcpGiveOutcome
import build.raft.app.data.parseMcpModelAccountsView
import build.raft.app.data.parseMcpModelAgentApps
import build.raft.app.data.parseMcpModelAppProfile
import build.raft.app.data.rowState
import build.raft.app.data.runMcpAgentAccountSteps
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for Agent Apps drawer MCP account choices, wire parsing, and write ordering
 * (RFC 087 W6, parity with `botiverse/slock` `#16234`, `#16240`, `#16243`, `#wg-mobile-sync:#239`).
 */
class McpAgentAccountChoicesTest {
    private val agentId = "ag-penny"
    private val viewerId = "u-ada"

    private fun sharedDefault(
        id: String = "s-def",
        status: McpConnectionStatus = McpConnectionStatus.Ready,
    ) = McpSharedAccountOption(
        connectionId = id,
        name = "Team Default",
        label = "team@acme.com",
        status = status,
        allAgents = true,
        signedInByUserId = "u-admin",
        signedInByDisplayName = "Admin",
        signedInByPresent = true,
    )

    private fun sharedPin(
        id: String = "s-ops",
        status: McpConnectionStatus = McpConnectionStatus.Ready,
    ) = McpSharedAccountOption(
        connectionId = id,
        name = "Ops Account",
        label = "ops@acme.com",
        status = status,
        allAgents = false,
    )

    private fun personal(
        id: String = "p-ada",
        status: McpConnectionStatus = McpConnectionStatus.Ready,
        agents: List<String> = emptyList(),
    ) = McpAccountOption(
        connectionId = id,
        name = "Ada Notion",
        label = "ada@acme.com",
        status = status,
        agentIds = agents,
    )

    @Test
    fun adminSwitchingPersonalToTeamDefaultWritesAssignmentBeforeAtomicTakeBack() {
        val own = personal("p-ada", agents = listOf(agentId))
        val def = sharedDefault("s-def")
        val pin = sharedPin("s-ops")
        val view =
            McpConnectionAuthorizationView(
                viewerRole = McpConnectionViewerRole.ServerManager,
                app = McpConnectionAuthorizationApp("Notion", McpConnectionAuthKind.OAuth),
                options =
                    McpConnectionAuthorizationOptions(
                        personal = McpPersonalAccountOptions(listOf(own), canConnectPersonal = true),
                        shared = McpSharedAccountOptions(listOf(def, pin), canConnectShared = true),
                    ),
                account = McpCurrentAccountSummary(McpAccountKind.Personal, "p-ada", "Ada Notion", "ada@acme.com", viewerId, "Ada"),
            )

        val model = mcpAgentAccountModel(view, agentId, viewerId, isOff = false)
        assertTrue(model.canPin)
        assertTrue(model.canEnable)
        assertEquals("personal:p-ada", model.initial)
        assertEquals(
            listOf("default", "pin:s-ops", "personal:p-ada", "new:personal", "new:shared"),
            model.choices.map { it.key },
        )

        val defaultChoice = model.choices.first { it.key == "default" }
        assertNull(mcpAgentAccountBlock(defaultChoice, model, view, isOff = false))
        assertEquals(
            listOf(
                McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true),
                McpAgentAccountStep.TakeBack("p-ada"),
            ),
            mcpAgentAccountSteps(defaultChoice, model, isOff = false),
        )
    }

    @Test
    fun nonAdminCreatorGetsSingleSharedRowNeverPinsAndTakesBackExpiredOwnAccount() {
        // slock #16243: viewer's own personal grant expired -> admission fell back to shared account,
        // but the expired grant stays in options.personal so viewer can take it back cleanly.
        val expiredOwn = personal("p-old", status = McpConnectionStatus.Expired, agents = listOf(agentId))
        val view =
            McpConnectionAuthorizationView(
                viewerRole = McpConnectionViewerRole.AgentManager,
                app = McpConnectionAuthorizationApp("Linear", McpConnectionAuthKind.OAuth),
                options =
                    McpConnectionAuthorizationOptions(
                        personal = McpPersonalAccountOptions(listOf(expiredOwn), canConnectPersonal = true),
                        shared = null,
                    ),
                account = McpCurrentAccountSummary(McpAccountKind.Shared, name = null, label = null),
                candidates = listOf(McpConnectionCandidate("s-def", "Team", isServerDefault = true, status = McpConnectionStatus.Ready)),
                binding = McpConnectionBinding(present = false),
            )

        val model = mcpAgentAccountModel(view, agentId, viewerId, isOff = false)
        assertFalse(model.canPin)
        assertTrue(model.canEnable)
        assertEquals("personal:p-old", model.initial)
        assertEquals(listOf("shared", "personal:p-old", "new:personal"), model.choices.map { it.key })

        // Current expired row is NOT blocked as NotReady (it is only where the viewer starts).
        val ownChoice = model.choices.first { it.key == "personal:p-old" }
        assertNull(mcpAgentAccountBlock(ownChoice, model, view, isOff = false))

        // Picking Shared takes back the expired personal grant without naming a connectionId.
        val sharedChoice = model.choices.first { it.key == "shared" }
        assertNull(mcpAgentAccountBlock(sharedChoice, model, view, isOff = false))
        assertEquals(
            listOf(
                McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true),
                McpAgentAccountStep.TakeBack("p-old"),
            ),
            mcpAgentAccountSteps(sharedChoice, model, isOff = false),
        )
    }

    @Test
    fun otherMembersPersonalAccountBlocksAllSharedChoicesWithOwnerFirst() {
        val view =
            McpConnectionAuthorizationView(
                viewerRole = McpConnectionViewerRole.ServerManager,
                app = McpConnectionAuthorizationApp("Notion", McpConnectionAuthKind.OAuth),
                options =
                    McpConnectionAuthorizationOptions(
                        personal = McpPersonalAccountOptions(emptyList(), canConnectPersonal = true),
                        shared = McpSharedAccountOptions(listOf(sharedDefault()), canConnectShared = true),
                    ),
                account = McpCurrentAccountSummary(McpAccountKind.Personal, null, null, null, "u-bob", "Bob"),
            )

        val model = mcpAgentAccountModel(view, agentId, viewerId, isOff = false)
        assertTrue(model.otherPersonalCurrent)
        assertEquals("current", model.initial)
        assertEquals(McpAgentAccountBlock.OwnerFirst, mcpAgentAccountBlock(model.choices.first { it.key == "default" }, model, view, false))
        assertEquals(McpAgentAccountBlock.OwnerFirst, mcpAgentAccountBlock(model.choices.first { it.key == "new:shared" }, model, view, false))
        assertNull(mcpAgentAccountBlock(model.choices.first { it.key == "new:personal" }, model, view, false))
    }

    @Test
    fun offAppBlocksObserverAndAfterSignInEnablesAndTakesBackWhenShared() {
        val own = personal("p-ada", agents = listOf(agentId))
        val observerView =
            McpConnectionAuthorizationView(
                viewerRole = McpConnectionViewerRole.Observer,
                app = McpConnectionAuthorizationApp("Linear", McpConnectionAuthKind.OAuth),
                options = McpConnectionAuthorizationOptions(McpPersonalAccountOptions(listOf(own), true), shared = null),
                account = null,
            )
        val obsModel = mcpAgentAccountModel(observerView, agentId, viewerId, isOff = true)
        assertFalse(obsModel.canEnable)
        assertNull(obsModel.initial)
        assertEquals(McpAgentAccountBlock.CannotEnable, mcpAgentAccountBlock(obsModel.choices.first { it.key == "personal:p-ada" }, obsModel, observerView, isOff = true))

        val adminView =
            observerView.copy(
                viewerRole = McpConnectionViewerRole.ServerManager,
                options =
                    McpConnectionAuthorizationOptions(
                        personal = McpPersonalAccountOptions(listOf(own), true),
                        shared = McpSharedAccountOptions(listOf(sharedDefault()), true),
                    ),
            )
        val adminModel = mcpAgentAccountModel(adminView, agentId, viewerId, isOff = false)
        assertEquals(
            listOf(
                McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true),
                McpAgentAccountStep.TakeBack("p-ada"),
            ),
            mcpAgentAccountAfterSignIn(McpAccountKind.Shared, adminModel, isOff = false),
        )
        assertEquals(
            listOf(McpAgentAccountStep.Assignment(includeConnectionId = false, enabled = true)),
            mcpAgentAccountAfterSignIn(McpAccountKind.Personal, adminModel, isOff = true),
        )
    }

    @Test
    fun legacyInitialChoiceAndAssignmentBodyOmitUnsetFields() {
        val view =
            McpConnectionAuthorizationView(
                viewerRole = McpConnectionViewerRole.ServerManager,
                app = McpConnectionAuthorizationApp("Linear", McpConnectionAuthKind.OAuth),
                candidates = listOf(McpConnectionCandidate("c-1", "Team", isServerDefault = true, status = McpConnectionStatus.Ready)),
                binding = McpConnectionBinding(present = false),
            )
        assertEquals("default", mcpAgentLegacyConnectionInitialChoice(view, McpConnectionAuthKind.OAuth, isOff = false))
        assertNull(mcpAgentLegacyConnectionInitialChoice(view, McpConnectionAuthKind.OAuth, isOff = true))

        assertEquals("""{"enabled":false}""", buildMcpAgentAssignmentBody(includeConnectionId = false, enabled = false))
        assertEquals("""{"connectionId":null,"enabled":true}""", buildMcpAgentAssignmentBody(includeConnectionId = true, connectionId = null, enabled = true))
        assertEquals("""{"connectionId":"c-1"}""", buildMcpAgentAssignmentBody(includeConnectionId = true, connectionId = "c-1", enabled = null))
    }

    @Test
    fun apiClientParsesAgentMcpCatalogSignedInByAndIgnores404OnTakeBack() = runTest {
        val calls = mutableListOf<String>()
        val fake =
            object : RaftManagedMcpConnectApi {
                override suspend fun getAgentMcpApps(agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "GET /mcp/agents/$agentId"
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """
                            {
                              "servers": [
                                {
                                  "id": "mcp-1",
                                  "name": "Notion",
                                  "description": "Team wiki",
                                  "authMode": "oauth",
                                  "enabled": true,
                                  "toolCatalog": [{"name":"search"},{"name":"read"}],
                                  "usage": {"lastInvokedAt": "2026-11-29T10:00:00Z"},
                                  "agentConnection": {
                                    "mode": "default",
                                    "status": "ready",
                                    "connectionName": "Team Notion",
                                    "grant": "automatic",
                                    "account": {
                                      "kind": "personal",
                                      "connectionId": "conn-1",
                                      "name": "Ada Notion",
                                      "label": "ada@acme.com",
                                      "ownerUserId": "u-ada",
                                      "ownerDisplayName": null
                                    }
                                  }
                                }
                              ]
                            }
                            """.trimIndent(),
                    )
                }

                override suspend fun getConnectionAuthorization(appId: String, agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """
                            {
                              "viewerRole": "server_manager",
                              "app": {"name": "Notion", "authKind": "oauth"},
                              "candidates": [{"connectionId":"s-def","name":"Team","isServerDefault":true,"status":"ready"}],
                              "binding": {"present": true, "visibleToViewer": true, "connectionId": "s-ops"},
                              "options": {
                                "personal": {"connections": [], "canConnectPersonal": true},
                                "shared": {
                                  "connections": [{
                                    "connectionId": "s-def",
                                    "name": "Team",
                                    "label": "team@acme.com",
                                    "status": "ready",
                                    "allAgents": true,
                                    "signedInBy": {"userId": "u-old", "departed": true, "displayName": null}
                                  }],
                                  "canConnectShared": true
                                }
                              }
                            }
                            """.trimIndent(),
                    )
                }

                override suspend fun addConnectionAgent(connectionId: String, agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "PUT /mcp/connections/$connectionId/agents/$agentId"
                    return HomeNetworkResponse(code = 200, bodyText = "{}")
                }

                override suspend fun removeConnectionAgent(connectionId: String, agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "DELETE /mcp/connections/$connectionId/agents/$agentId"
                    return HomeNetworkResponse(code = 404, bodyText = """{"code":"managed_mcp_connection_not_found"}""")
                }

                override suspend fun putAgentAssignment(agentId: String, appId: String, body: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "PUT /mcp/agents/$agentId/assignments/$appId $body"
                    return HomeNetworkResponse(code = 200, bodyText = "{}")
                }

                override suspend fun startConnectionOAuth(appId: String, body: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(code = 500, bodyText = null)

                override suspend fun pollOAuthAttempt(attemptId: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(code = 500, bodyText = null)
            }

        val client = RaftManagedMcpConnectApiClient(fake)
        val apps = assertIs<DataResult.Content<*>>(client.getAgentMcpApps(agentId)).data as List<*>
        assertEquals(1, apps.size)
        val app = apps.single() as build.raft.app.data.McpAgentAppView
        assertEquals("Notion", app.name)
        assertEquals(2, app.toolCount)
        assertTrue(app.isGrantedToAgent())
        assertEquals(McpAgentGrantKind.Automatic, app.effectiveGrant())
        assertEquals(McpAgentAppRowState.Default, app.effectiveConnection().rowState())
        assertTrue(app.effectiveConnection().account!!.ownerDeparted)
        assertNull(app.effectiveConnection().account!!.ownerDisplayName)

        val auth = assertIs<DataResult.Content<McpConnectionAuthorizationView>>(client.getConnectionAuthorization("mcp-1", agentId)).data
        assertEquals(1, auth.candidates.size)
        assertTrue(auth.binding.present)
        assertEquals("s-ops", auth.binding.connectionId)
        val shared = auth.options!!.shared!!.connections.single()
        assertTrue(shared.signedInByPresent)
        assertTrue(shared.signedInByDeparted)
        assertEquals("u-old", shared.signedInByUserId)

        // runMcpAgentAccountSteps ignores 404 on TakeBack and preserves Assignment-before-TakeBack order.
        val stepRes =
            runMcpAgentAccountSteps(
                apiClient = client,
                appId = "mcp-1",
                agentId = agentId,
                steps =
                    listOf(
                        McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true),
                        McpAgentAccountStep.TakeBack("p-deleted"),
                    ),
            )
        assertIs<DataResult.Content<Unit>>(stepRes)
        assertEquals(
            listOf(
                "GET /mcp/agents/$agentId",
                """PUT /mcp/agents/$agentId/assignments/mcp-1 {"connectionId":null,"enabled":true}""",
                "DELETE /mcp/connections/p-deleted/agents/$agentId",
            ),
            calls,
        )
    }

    @Test
    fun mcpAccountModelAgentAppsParserExclusionsAndErrorPredicatesMatchServerContract() = runTest {
        val calls = mutableListOf<String>()
        var nextModelAppsResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """
                    [
                      {
                        "appId": "app-shared",
                        "app": { "id": "app-shared", "name": "Linear", "logoUrl": "https://cdn.example/linear.png" },
                        "uses": { "kind": "shared", "legacyPin": true },
                        "status": "ready",
                        "excluded": false,
                        "setBy": null,
                        "canExclude": true,
                        "canUnexclude": false
                      },
                      {
                        "appId": "app-personal",
                        "app": { "id": "app-personal", "name": "Notion", "logoUrl": null },
                        "uses": { "kind": "personal", "accountId": "acc-1", "ownerUserId": "u-bob", "ownerDisplayName": "Bob" },
                        "status": "needs_sign_in",
                        "excluded": false,
                        "setBy": null,
                        "canExclude": false,
                        "canUnexclude": false
                      },
                      {
                        "appId": "app-excluded",
                        "app": { "id": "app-excluded", "name": "GitHub", "logoUrl": null },
                        "uses": { "kind": "none", "reason": "excluded", "setBy": "creator" },
                        "status": "none",
                        "excluded": true,
                        "setBy": "admin",
                        "canExclude": false,
                        "canUnexclude": false
                      },
                      {
                        "appId": "app-nosignin",
                        "app": { "id": "app-nosignin", "name": "Docs", "logoUrl": null },
                        "uses": { "kind": "no_sign_in" },
                        "status": "ready"
                      },
                      {
                        "appId": "app-future",
                        "app": { "id": "app-future", "name": "Future", "logoUrl": null },
                        "uses": { "kind": "service_identity" },
                        "status": "ready"
                      }
                    ]
                    """.trimIndent(),
            )
        val transport =
            object : RaftManagedMcpConnectApi {
                override suspend fun getConnectionAuthorization(appId: String, agentId: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(501, null)

                override suspend fun addConnectionAgent(connectionId: String, agentId: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(501, null)

                override suspend fun putAgentAssignment(agentId: String, appId: String, body: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(501, null)

                override suspend fun startConnectionOAuth(appId: String, body: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(501, null)

                override suspend fun pollOAuthAttempt(attemptId: String, serverIdOverride: ServerId?) =
                    HomeNetworkResponse(501, null)

                override suspend fun getAgentMcpModelApps(agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "GET /mcp/agents/$agentId/apps"
                    return nextModelAppsResponse
                }

                override suspend fun putMcpModelAgentExclusion(appId: String, agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "PUT /mcp/apps/$appId/exclusions/$agentId"
                    return HomeNetworkResponse(200, """{"agentId":"$agentId","excluded":true,"setBy":"creator","canExclude":false,"canUnexclude":true}""")
                }

                override suspend fun deleteMcpModelAgentExclusion(appId: String, agentId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    calls += "DELETE /mcp/apps/$appId/exclusions/$agentId"
                    return HomeNetworkResponse(403, """{"error":"Admin exclusion","code":"$MCP_EXCLUSION_FORBIDDEN_CODE"}""")
                }
            }
        val client = RaftManagedMcpConnectApiClient(transport)
        val loaded = assertIs<DataResult.Content<List<McpModelAgentApp>>>(client.getAgentMcpModelApps(agentId)).data
        assertEquals(5, loaded.size)
        assertEquals(McpModelAgentUses.Shared(legacyPin = true), loaded[0].uses)
        assertEquals("shared", loaded[0].accountParam)
        assertTrue(loaded[0].canExclude)
        assertFalse(loaded[0].isExcluded)

        assertEquals(McpModelAgentUses.Personal("acc-1", "u-bob", "Bob"), loaded[1].uses)
        assertEquals("acc-1", loaded[1].accountParam)
        assertEquals(McpModelAgentAppStatus.NeedsSignIn, loaded[1].status)

        // Top-level `setBy` takes precedence over `uses.setBy` (`slock#18150`).
        assertTrue(loaded[2].isExcluded)
        assertEquals(McpExclusionSetBy.Admin, loaded[2].effectiveSetBy)
        assertNull(loaded[2].accountParam)

        assertEquals(McpModelAgentUses.NoSignIn, loaded[3].uses)
        assertEquals(McpModelAgentUses.Unknown("service_identity"), loaded[4].uses)

        assertIs<DataResult.Content<Unit>>(client.excludeAgentFromMcpApp("app-shared", agentId))
        val staleDelete = assertIs<DataResult.Error>(client.unexcludeAgentFromMcpApp("app-excluded", agentId))
        assertTrue(staleDelete.error.isMcpExclusionStale())

        nextModelAppsResponse = HomeNetworkResponse(404, """{"error":"off","code":"$MCP_ACCOUNT_MODEL_OFF_CODE"}""")
        val modelOff = assertIs<DataResult.Error>(client.getAgentMcpModelApps(agentId))
        assertTrue(modelOff.error.isMcpAccountModelOff())

        assertTrue(ScreenError(code = "http_409", serverCode = MCP_LEGACY_WRITE_RETIRED_CODE).isMcpLegacyWriteRetired())
        assertEquals(McpAppErrorCode.LegacyWriteRetired, ScreenError(code = "http_409", serverCode = MCP_LEGACY_WRITE_RETIRED_CODE).mcpAppErrorCode())
        assertTrue(ScreenError(code = "http_404", serverCode = MCP_AGENT_NOT_FOUND_CODE).isMcpExclusionStale())
        assertTrue(ScreenError(code = "http_404", serverCode = MCP_EXCLUSION_NOT_FOUND_CODE).isMcpExclusionStale())
        assertFalse(ScreenError(code = "http_500", serverCode = "internal_error").isMcpExclusionStale())

        // Given-agent block classification (`slock#18187`).
        assertNull(mcpModelGivenAgentBlock("active"))
        assertEquals(McpModelGivenAgentBlock.Admin, mcpModelGivenAgentBlock("disabled_by_admin"))
        assertEquals(McpModelGivenAgentBlock.Creator, mcpModelGivenAgentBlock("disabled_by_creator"))
        assertEquals(McpModelGivenAgentBlock.Other, mcpModelGivenAgentBlock("future_status"))
        assertEquals(McpModelGivenAgentBlock.Other, mcpModelGivenAgentBlock(null))
        assertNull(parseMcpModelAgentApps("{}"))

        assertEquals(
            listOf(
                "GET /mcp/agents/$agentId/apps",
                "PUT /mcp/apps/app-shared/exclusions/$agentId",
                "DELETE /mcp/apps/app-excluded/exclusions/$agentId",
                "GET /mcp/agents/$agentId/apps",
            ),
            calls,
        )
    }

    @Test
    fun mcpModelMultiSharedAccountsAndAccountsViewParsing() {
        val rawAgentApps =
            """
            [
              {"appId":"app-default","app":{"id":"app-default","name":"Linear"},"uses":{"kind":"shared","accountId":"sh-def","isDefault":true,"label":"team@acme.com"},"status":"ready"},
              {"appId":"app-named-label","app":{"id":"app-named-label","name":"GitHub"},"uses":{"kind":"shared","accountId":"sh-ops","isDefault":false,"label":"ops@acme.com"},"status":"needs_sign_in"},
              {"appId":"app-named-nolabel","app":{"id":"app-named-nolabel","name":"Slack"},"uses":{"kind":"shared","accountId":"sh-2","isDefault":false,"label":null},"status":"ready"},
              {"appId":"app-named-missing-id","app":{"id":"app-named-missing-id","name":"Jira"},"uses":{"kind":"shared","isDefault":false},"status":"ready"},
              {"appId":"app-layered","app":{"id":"app-layered","name":"Figma"},"uses":{"kind":"none","reason":"excluded","setBy":"admin"},"status":"none","excluded":true,"setBy":"admin","creatorOff":true,"adminExcluded":true}
            ]
            """.trimIndent()
        val parsed = checkNotNull(parseMcpModelAgentApps(rawAgentApps))
        assertEquals(5, parsed.size)
        val defaultShared = assertIs<McpModelAgentUses.Shared>(parsed[0].uses)
        assertFalse(defaultShared.isNamedShared)
        assertEquals("shared", parsed[0].accountParam)
        assertEquals("team@acme.com", defaultShared.label)

        val namedWithLabel = assertIs<McpModelAgentUses.Shared>(parsed[1].uses)
        assertTrue(namedWithLabel.isNamedShared)
        assertEquals("sh-ops", parsed[1].accountParam)
        assertEquals("ops@acme.com", namedWithLabel.label)

        val namedNoLabel = assertIs<McpModelAgentUses.Shared>(parsed[2].uses)
        assertTrue(namedNoLabel.isNamedShared)
        assertEquals("sh-2", parsed[2].accountParam)
        assertNull(namedNoLabel.label)

        val namedMissingId = assertIs<McpModelAgentUses.Shared>(parsed[3].uses)
        assertFalse(namedMissingId.isNamedShared)
        assertEquals("shared", parsed[3].accountParam)

        assertTrue(parsed[4].creatorOff)
        assertTrue(parsed[4].adminExcluded)
        assertEquals(McpExclusionSetBy.Creator, parsed[4].effectiveSetBy)

        // Accounts view + connect kinds + shared-account conflict (`slock#18291`).
        val viewJson =
            """
            {
              "appId": "app-linear",
              "authMode": "oauth",
              "membersCanConnect": true,
              "can": { "connectShared": true, "connectPersonal": true, "manageExclusions": true, "addShared": true },
              "excludedAgentIds": [],
              "shared": { "accountId": "sh-1", "isDefault": true, "status": "ready", "label": "team@acme.com" },
              "sharedAccounts": [{ "accountId": "sh-1", "isDefault": true, "status": "ready", "label": "team@acme.com" }],
              "personal": [{ "accountId": "p-1", "isMine": true, "owner": { "userId": "u-1", "displayName": "Ada" }, "label": "ada@acme.com", "status": "ready", "agents": [{ "agentId": "ag-1", "canTakeBack": true, "status": "active" }], "canEdit": true }],
              "agents": [{ "agentId": "ag-1", "excluded": false, "uses": { "kind": "personal", "accountId": "p-1", "ownerUserId": "u-1", "ownerDisplayName": "Ada" }, "status": "ready" }]
            }
            """.trimIndent()
        val view = checkNotNull(parseMcpModelAccountsView(viewJson))
        assertEquals("app-linear", view.appId)
        assertEquals(1, view.sharedAccounts.size)
        assertEquals(1, view.personal.size)
        assertEquals(listOf("ag-1"), view.personal.single().agents.map { it.agentId })
        val kindsWithMine = mcpModelConnectKinds(view)
        assertFalse(kindsWithMine.shared)
        assertTrue(kindsWithMine.addShared)
        assertFalse(kindsWithMine.personal)
        val kindsNoMine = mcpModelConnectKinds(view.copy(personal = emptyList(), shared = null, sharedAccounts = emptyList()))
        assertTrue(kindsNoMine.shared)
        assertFalse(kindsNoMine.addShared)
        assertTrue(kindsNoMine.personal)

        val profile = checkNotNull(parseMcpModelAppProfile("""{"profile":{"id":"app-linear","name":"Linear","logoUrl":"https://cdn/linear.png"}}""", "fallback"))
        assertEquals(McpModelAppProfile("app-linear", "Linear", "https://cdn/linear.png"), profile)

        val outcome = checkNotNull(parseMcpGiveOutcome("""{"given":["ag-1"],"notGiven":[{"agentId":"ag-2","reason":"uses_another_shared_account"}],"removed":["ag-3"]}"""))
        assertEquals(listOf("ag-1"), outcome.given)
        assertEquals(listOf(McpNotGiven("ag-2", "uses_another_shared_account")), outcome.notGiven)
        assertEquals(listOf("ag-3"), outcome.removed)

        assertTrue(ScreenError(code = "http_409", serverCode = MCP_ACCOUNT_EXISTS_CODE).isMcpSharedAccountConflict())
        assertTrue(ScreenError(code = "http_409", serverCode = MCP_ACCOUNT_EXISTS_CODE).isMcpAccountExists())
        assertFalse(ScreenError(code = "http_409", serverCode = MCP_LEGACY_WRITE_RETIRED_CODE).isMcpSharedAccountConflict())
        assertFalse(ScreenError(code = "http_409", serverCode = MCP_APP_COMPLETION_UNAVAILABLE_CODE).isMcpSharedAccountConflict())
    }
}
