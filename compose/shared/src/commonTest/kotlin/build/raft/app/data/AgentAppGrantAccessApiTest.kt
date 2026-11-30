@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class AgentAppGrantAccessApiTest {
    private class RecordingNetworkClient(
        var response: HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = """{"apps":[]}"""),
    ) : RaftNetworkClient {
        var lastPriority: DataRequestPriority? = null
        var lastPath: String? = null
        var lastMethod: String? = null
        var lastBodyText: String? = null

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            lastPriority = priority
            lastPath = path
            lastMethod = method
            lastBodyText = bodyText
            return response
        }
    }

    @Test
    fun agentGrantableAppsDecodesCanonicalPayloadAndSurfaces403WithTraceId() = runTest {
        val network =
            RecordingNetworkClient(
                HomeNetworkResponse(
                    code = 200,
                    bodyText =
                        """
                        {
                          "apps": [
                            {
                              "clientId": "cli-stamp",
                              "clientKey": "stamp",
                              "name": "Stamp",
                              "description": "Code review gateway",
                              "logoUrl": "https://stamp.build/icon.png",
                              "scopes": ["openid", "profile", "agent:event:write"]
                            },
                            {
                              "clientId": "   ",
                              "clientKey": "bad",
                              "name": "Broken"
                            }
                          ]
                        }
                        """.trimIndent(),
                ),
            )
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network))
        val ok = assertIs<DataResult.Content<List<AgentGrantableApp>>>(client.agentGrantableApps(MemberId("ag-1")))
        assertEquals(DataRequestPriority.Visible, network.lastPriority)
        assertEquals("integrations/agents/ag-1/grantable-apps", network.lastPath)
        assertEquals("GET", network.lastMethod)
        assertEquals(1, ok.data.size)
        val app = ok.data.single()
        assertEquals("cli-stamp", app.clientId)
        assertEquals("stamp", app.clientKey)
        assertEquals("Stamp", app.name)
        assertEquals("Code review gateway", app.description)
        assertEquals("https://stamp.build/icon.png", app.logoUrl)
        assertEquals(listOf("openid", "profile", "agent:event:write"), app.scopes)

        val trace = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6"
        network.response =
            HomeNetworkResponse(
                code = 403,
                bodyText = """{"code":"insufficient_role","error":"Only admins or the creator can manage apps"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace)),
            )
        val forbidden = assertIs<DataResult.NoPermission>(client.agentGrantableApps(MemberId("ag-1")))
        assertEquals("Only admins or the creator can manage apps", forbidden.blocker.serverMessage)
        assertEquals(trace, forbidden.blocker.traceId)

        network.response =
            HomeNetworkResponse(
                code = 500,
                bodyText = """{"error":"Upstream unavailable"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace)),
            )
        val err = assertIs<DataResult.Error>(client.agentGrantableApps(MemberId("ag-1")))
        assertTrue(err.error.retryable)
        assertEquals("Upstream unavailable", err.error.serverMessage)
        assertEquals(trace, err.error.traceId)
    }

    @Test
    fun grantAgentAppAccessSendsPostBodyAccepts201And200AndSurfacesRefusals() = runTest {
        val network =
            RecordingNetworkClient(
                HomeNetworkResponse(
                    code = 201,
                    bodyText = """{"grantId":"gr-1","created":true,"scopes":["openid","agent:event:write"]}""",
                ),
            )
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network))
        val created =
            assertIs<DataResult.Content<AgentGrantAppResult>>(
                client.grantAgentAppAccess(
                    agentId = MemberId("ag-1"),
                    clientId = "cli-stamp",
                    scopes = listOf("openid", "agent:event:write"),
                ),
            )
        assertEquals(DataRequestPriority.Foreground, network.lastPriority)
        assertEquals("integrations/agents/ag-1/grants", network.lastPath)
        assertEquals("POST", network.lastMethod)
        val bodyObj = Json.parseToJsonElement(network.lastBodyText!!).jsonObject
        assertEquals("cli-stamp", bodyObj["clientId"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("openid", "agent:event:write"),
            bodyObj["scopes"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertEquals("gr-1", created.data.grantId)
        assertEquals(true, created.data.created)
        assertEquals(listOf("openid", "agent:event:write"), created.data.scopes)

        // 200 existing active grant covering scopes is also accepted.
        network.response =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"grantId":"gr-1","created":false,"scopes":["openid"]}""",
            )
        val existing =
            assertIs<DataResult.Content<AgentGrantAppResult>>(
                client.grantAgentAppAccess(MemberId("ag-1"), "cli-stamp", listOf("openid")),
            )
        assertEquals(false, existing.data.created)

        // 403 admin block surfaces server error message + trace ID.
        val trace = "11223344556677889900aabbccddeeff"
        network.response =
            HomeNetworkResponse(
                code = 403,
                bodyText = """{"code":"agent_access_blocked_by_admin","error":"Blocked by a server admin"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace)),
            )
        val blocked =
            assertIs<DataResult.NoPermission>(
                client.grantAgentAppAccess(MemberId("ag-1"), "cli-stamp", listOf("openid")),
            )
        assertEquals("Blocked by a server admin", blocked.blocker.serverMessage)
        assertEquals(trace, blocked.blocker.traceId)
    }

    @Test
    fun mcpGrantChoiceHelpersMatchWebContract() {
        val expiredDefault =
            McpConnectionCandidate(
                connectionId = "c-def-exp",
                name = "Team Default",
                status = McpConnectionStatus.Expired,
                isServerDefault = true,
            )
        val readyOther =
            McpConnectionCandidate(
                connectionId = "c-ready-1",
                name = "Pinned",
                status = McpConnectionStatus.Ready,
                isServerDefault = false,
            )
        val readyDefault =
            McpConnectionCandidate(
                connectionId = "c-def-ready",
                name = "Server Default",
                status = McpConnectionStatus.Ready,
                isServerDefault = true,
            )

        // Prefers ready server default when present.
        val both = listOf(readyOther, readyDefault)
        assertEquals("c-def-ready", initialMcpGrantCandidate(both))
        assertNull(mcpGrantConnectionId(both, "c-def-ready"))
        assertEquals("c-ready-1", mcpGrantConnectionId(both, "c-ready-1"))

        // Falls back to first ready candidate when server default is not ready.
        val fallbackList = listOf(expiredDefault, readyOther)
        assertEquals("c-ready-1", initialMcpGrantCandidate(fallbackList))
        assertNull(initialMcpGrantCandidate(listOf(expiredDefault)))

        // buildMcpGrantAssignmentStep matches web useMcpGrantChoice.body().
        val noneStep = buildMcpGrantAssignmentStep(McpConnectionAuthKind.None, both, "c-ready-1")
        assertEquals(McpAgentAccountStep.Assignment(includeConnectionId = false, connectionId = null, enabled = true), noneStep)

        val defaultStep = buildMcpGrantAssignmentStep(McpConnectionAuthKind.OAuth, both, "c-def-ready")
        assertEquals(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true), defaultStep)

        val pinnedStep = buildMcpGrantAssignmentStep(McpConnectionAuthKind.OAuth, both, "c-ready-1")
        assertEquals(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = "c-ready-1", enabled = true), pinnedStep)

        val noReadyStep = buildMcpGrantAssignmentStep(McpConnectionAuthKind.OAuth, listOf(expiredDefault), null)
        assertEquals(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true), noReadyStep)
    }

    @Test
    fun getAgentMcpAppsDistinguishesAbsentAccountFromExplicitNullAccount() = runTest {
        val network =
            RecordingNetworkClient(
                HomeNetworkResponse(
                    code = 200,
                    bodyText =
                        """
                        {
                          "servers": [
                            {
                              "id": "mcp-legacy",
                              "name": "Legacy",
                              "authMode": "oauth",
                              "agentConnection": {
                                "mode": "default",
                                "status": "ready",
                                "connectionName": "Team",
                                "grant": "automatic"
                              }
                            },
                            {
                              "id": "mcp-refused",
                              "name": "Notion",
                              "authMode": "oauth",
                              "agentConnection": {
                                "mode": "default",
                                "status": "login_required",
                                "grant": "automatic",
                                "account": null
                              }
                            },
                            {
                              "id": "mcp-shared",
                              "name": "Linear",
                              "authMode": "oauth",
                              "agentConnection": {
                                "mode": "default",
                                "status": "ready",
                                "grant": "automatic",
                                "account": {
                                  "kind": "shared",
                                  "connectionId": "c-1",
                                  "name": "Team",
                                  "label": "team@acme.com"
                                }
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                ),
            )
        val client = RaftManagedMcpConnectApiClient(RaftManagedMcpConnectNetworkApi(network))
        val ok = assertIs<DataResult.Content<List<McpAgentAppView>>>(client.getAgentMcpApps("ag-1"))
        assertEquals(3, ok.data.size)

        val legacy = ok.data[0].effectiveConnection()
        assertEquals(false, legacy.accountPresent)
        assertNull(legacy.account)

        val refused = ok.data[1].effectiveConnection()
        assertEquals(true, refused.accountPresent)
        assertNull(refused.account)
        assertEquals(McpAgentConnectionStatus.LoginRequired, refused.status)

        val shared = ok.data[2].effectiveConnection()
        assertEquals(true, shared.accountPresent)
        assertEquals("team@acme.com", shared.account?.label)
    }

    @Test
    fun agentAppLoginsDecodesClientLogoUrl() = runTest {
        val network =
            RecordingNetworkClient(
                HomeNetworkResponse(
                    code = 200,
                    bodyText =
                        """
                        [
                          {
                            "id": "g-1",
                            "type": "active",
                            "clientId": "stamp",
                            "clientName": "Stamp",
                            "clientHomepageUrl": "https://stamp.build",
                            "clientLogoUrl": "https://stamp.build/logo.png",
                            "scopes": ["openid", "profile"]
                          }
                        ]
                        """.trimIndent(),
                ),
            )
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network))
        val ok = assertIs<DataResult.Content<AgentIntegrationsPage>>(client.agentIntegrations(MemberId("ag-1")))
        assertEquals("https://stamp.build/logo.png", ok.data.items.single().clientLogoUrl)
    }
}
