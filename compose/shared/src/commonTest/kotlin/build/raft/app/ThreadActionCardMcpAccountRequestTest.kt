package build.raft.app

import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAccountRequestAnswerKind
import build.raft.app.data.McpAccountRequestCallResult
import build.raft.app.data.McpAccountRequestNotGivenReason
import build.raft.app.data.McpAccountRequestUseOutcome
import build.raft.app.data.McpOAuthStartRequest
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.RaftManagedMcpConnectApi
import build.raft.app.data.RaftManagedMcpConnectApiClient
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.buildMcpAccountRequestDeclineBody
import build.raft.app.data.buildMcpAccountRequestUseBody
import build.raft.app.data.buildMcpOAuthStartBody
import build.raft.app.data.evaluateThreadActionCardAccess
import build.raft.app.data.expiredAsOf
import build.raft.app.data.isMcpAccountRequestAction
import build.raft.app.data.mcpAccountRequestAsksViewer
import build.raft.app.data.parseMcpAccountRequestUseOutcome
import build.raft.app.data.parseMcpAccountRequestView
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.model.ServerId
import build.raft.app.thread.ACTION_CARD_MCP_ACCOUNT_REQUEST_ASKED_OF_KEY
import build.raft.app.thread.ACTION_CARD_MCP_LOGIN_REQUIRED_NOTICE_KEY
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.mcpAccountRequestServedNames
import build.raft.app.thread.withoutMcpConnectCardLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure-Kotlin unit tests for `#wg-apps-ux:#46` (`mobile-08`, addressed `integration:connect_mcp`
 * account-request card parity with `botiverse/slock#17647` / `#17657`).
 */
class ThreadActionCardMcpAccountRequestTest {
    private val scoutAgentId = "00000000-0000-4000-8000-000000000001"
    private val avaUserId = "00000000-0000-4000-8000-000000000002"
    private val wendyUserId = "00000000-0000-4000-8000-000000000003"

    private fun accountRequestSpecJson(
        includeAskedOf: Boolean = true,
        includeLegacyNotice: Boolean = false,
        includeAppParam: Boolean = true,
    ): String {
        val children = buildList {
            if (includeAskedOf) add("\"askedOf\"")
            if (includeLegacyNotice) add("\"notice\"")
        }.joinToString(",")
        val askedOfElement =
            if (includeAskedOf) {
                ""","askedOf":{"type":"Text","props":{"tone":"muted","text":{"key":"actionCard.mcpAccountRequest.askedOf","text":{"en":"Asked of {person}"},"params":{"person":{"kind":"user","id":"$avaUserId","fallback":"Ava"}}}}}"""
            } else {
                ""
            }
        val noticeElement =
            if (includeLegacyNotice) {
                ""","notice":{"type":"Notice","props":{"tone":"info","text":{"key":"actionCard.mcp.loginRequired","text":{"en":"Sign in on web."}}}}"""
            } else {
                ""
            }
        val titleParams =
            if (includeAppParam) {
                """{"agent":{"kind":"agent","id":"$scoutAgentId","fallback":"Scout"},"app":"Notion"}"""
            } else {
                """{"agent":{"kind":"agent","id":"$scoutAgentId","fallback":"Scout"}}"""
            }
        return """
            {"catalog":"action-card.v1","icon":"plug",
             "title":{"key":"actionCard.mcpAccountRequest.title","text":{"en":"{agent} wants to use your {app} account"},"params":$titleParams},
             "spec":{"root":"root","elements":{
               "root":{"type":"Stack","props":{"direction":"column","wrap":false},"children":[$children]}$askedOfElement$noticeElement
             }}}
        """.trimIndent()
    }

    @Test
    fun wirePrefersAction24hExpiresAtAndPreservesAddresseeAcrossMetadataRoundTrip() {
        val raw =
            """
            {
              "kind": "action-card",
              "state": "prepared",
              "sourceServerId": "srv-1",
              "expiresAt": "2026-12-30T10:00:00.000Z",
              "action": {
                "type": "integration:connect_mcp",
                "mcpServerId": "app-notion",
                "agentId": "$scoutAgentId",
                "reason": "login_required",
                "addressee": { "kind": "user", "userId": "$avaUserId" },
                "expiresAt": "2026-12-01T10:00:00.000Z"
              },
              "presentation": {
                "card": ${accountRequestSpecJson()}
              }
            }
            """.trimIndent()
        val wire = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), raw)
        val card = assertNotNull(wire.toThreadActionCard())
        assertTrue(card.isMcpAccountRequestAction)
        assertTrue(card.mcpAccountRequestAsksViewer(avaUserId.uppercase()))
        assertFalse(card.mcpAccountRequestAsksViewer(wendyUserId))
        // 24h action.expiresAt takes precedence over 30-day envelope meta.expiresAt.
        assertEquals("2026-12-01T10:00:00.000Z", card.expiresAt)

        // Round-trips cleanly through projected message metadata.
        val restored = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertTrue(restored.isMcpAccountRequestAction)
        assertEquals(avaUserId, restored.questionAddresseeUserId)
        assertEquals("2026-12-01T10:00:00.000Z", restored.expiresAt)

        // Past the 24h action deadline (before 30-day envelope), expiredAsOf marks it expired.
        val before24h = 1_796_119_199_000L // 2026-12-01T09:59:59Z
        val after24h = 1_796_119_201_000L // 2026-12-01T10:00:01Z
        assertTrue(restored.expiredAsOf(before24h).isPrepared)
        assertTrue(restored.expiredAsOf(after24h).isExpired)
    }

    @Test
    fun addressedCardBypassesMcpConnectFlagAndStripsAskedOfAndLoginNotice() {
        val card =
            ThreadActionCard(
                type = ConnectMcpActionCardType,
                state = "prepared",
                mcpServerId = "app-notion",
                agentId = scoutAgentId,
                questionAddresseeUserId = avaUserId,
                presentationCardJson = accountRequestSpecJson(includeAskedOf = true, includeLegacyNotice = true),
            )
        // Renders spec directly (no client flag gate).
        val rendered = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        val served = mcpAccountRequestServedNames(rendered)
        assertEquals("Scout", served.agent)
        assertEquals("Notion", served.app)
        assertEquals("Ava", served.person)

        val stripped = rendered.spec.withoutMcpConnectCardLines()
        assertFalse("askedOf" in stripped.elements)
        assertFalse("notice" in stripped.elements)
        assertTrue(
            stripped.elements.values.none { node ->
                (node is ActionCardSpecDisplayElement.Notice && node.text.key == ACTION_CARD_MCP_LOGIN_REQUIRED_NOTICE_KEY) ||
                    (node is ActionCardSpecDisplayElement.Text &&
                        (node.text as? ActionCardSpecContent.Message)?.msg?.key == ACTION_CARD_MCP_ACCOUNT_REQUEST_ASKED_OF_KEY)
            }
        )
    }

    @Test
    fun accessEvaluationReturnsMcpAccountRequestWaitingForNonAddresseeOnly() {
        val card =
            ThreadActionCard(
                type = ConnectMcpActionCardType,
                state = "prepared",
                sourceServerId = "srv-1",
                mcpServerId = "app-notion",
                agentId = scoutAgentId,
                questionAddresseeUserId = avaUserId,
            )
        val addresseeBlocked =
            evaluateThreadActionCardAccess(
                card = card,
                viewerServerId = "srv-1",
                viewerUserId = avaUserId,
                viewerServerRole = "member",
                carrierArchived = false,
                carrierJoined = true,
                carrierIsDirectMessage = false,
                carrierIsLounge = false,
                carrierChannelName = "general",
                canMigrateAgent = null,
                migrateAgentName = null,
                canFederateChannels = null,
                preparedRequestAddressedToViewer = false,
                preparedRequestAddresseeName = "Ava",
            )
        assertNull(addresseeBlocked)

        val otherBlocked =
            evaluateThreadActionCardAccess(
                card = card,
                viewerServerId = "srv-1",
                viewerUserId = wendyUserId,
                viewerServerRole = "member",
                carrierArchived = false,
                carrierJoined = true,
                carrierIsDirectMessage = false,
                carrierIsLounge = false,
                carrierChannelName = "general",
                canMigrateAgent = null,
                migrateAgentName = null,
                canFederateChannels = null,
                preparedRequestAddressedToViewer = false,
                preparedRequestAddresseeName = "Ava",
            )
        assertEquals(ThreadActionCardBlockedReason.McpAccountRequestWaiting("Ava"), otherBlocked)
    }

    @Test
    fun requestBodiesAndStrictResponseParsersMatchSlockContract() {
        assertEquals("{}", buildMcpAccountRequestUseBody())
        val withConn = Json.parseToJsonElement(buildMcpAccountRequestUseBody(connectionId = "conn-1")).jsonObject
        assertEquals("conn-1", withConn["connectionId"]?.jsonPrimitive?.content)
        assertNull(withConn["confirmed"])

        val withConfirmed = Json.parseToJsonElement(buildMcpAccountRequestUseBody(confirmed = true)).jsonObject
        assertTrue(withConfirmed["confirmed"]?.jsonPrimitive?.boolean == true)
        assertNull(withConfirmed["connectionId"])

        assertEquals("{}", buildMcpAccountRequestDeclineBody(stopAsking = false))
        val stopBody = Json.parseToJsonElement(buildMcpAccountRequestDeclineBody(stopAsking = true)).jsonObject
        assertTrue(stopBody["stopAsking"]?.jsonPrimitive?.boolean == true)

        val view =
            assertNotNull(
                parseMcpAccountRequestView(
                    """
                    {
                      "app": { "id": "app-1", "name": "Notion" },
                      "agent": { "id": "ag-1", "name": "Scout" },
                      "agentIsYours": false,
                      "agentOwner": { "userId": "u-wendy", "displayName": "Wendy" },
                      "myAnswer": "declined",
                      "account": null,
                      "stopAsking": true
                    }
                    """.trimIndent()
                )
            )
        assertEquals("Notion", view.subject.app.name)
        assertEquals("Scout", view.subject.agent.name)
        assertFalse(view.subject.agentIsYours)
        assertEquals("Wendy", view.subject.agentOwner?.displayName)
        assertEquals(McpAccountRequestAnswerKind.Declined, view.myAnswer)
        assertTrue(view.stopAsking)

        // Confirm parses total toolCount and ignores unchecked readOnlyCount.
        val confirm =
            assertIs<McpAccountRequestUseOutcome.Confirm>(
                parseMcpAccountRequestUseOutcome(
                    """
                    {
                      "outcome": "confirm",
                      "app": { "id": "app-1", "name": "Notion" },
                      "agent": { "id": "ag-1", "name": "Scout" },
                      "agentIsYours": false,
                      "agentOwner": null,
                      "accounts": [{ "connectionId": "c-1", "name": "Notion", "label": "ava@acme.com" }],
                      "tools": { "count": 14, "readOnlyCount": 9 }
                    }
                    """.trimIndent()
                )
            )
        assertEquals(14, confirm.toolCount)
        assertNull(confirm.subject.agentOwner)
        assertEquals("ava@acme.com", confirm.accounts.single().label)

        // Unknown outcome or malformed payload returns null (never silently coerced).
        assertNull(
            parseMcpAccountRequestUseOutcome(
                """{"outcome":"future_step","app":{"id":"a","name":"N"},"agent":{"id":"b","name":"S"},"agentIsYours":true,"agentOwner":null}"""
            )
        )
        assertNull(
            parseMcpAccountRequestUseOutcome(
                """{"outcome":"confirm","app":{"id":"a","name":"N"},"agent":{"id":"b","name":"S"},"agentIsYours":true,"agentOwner":null,"accounts":[],"tools":{"count":"14"}}"""
            )
        )
    }

    @Test
    fun apiClientBranchesOnHttpStatusFor410And404And409() = runTest {
        var nextGet = HomeNetworkResponse(code = 404, bodyText = """{"error":"Not found"}""")
        var nextUse = HomeNetworkResponse(code = 410, bodyText = """{"error":"Expired"}""")
        var nextDecline = HomeNetworkResponse(code = 409, bodyText = """{"error":"App disabled","code":"$MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE"}""")
        val seenServerIds = mutableListOf<String?>()
        val api =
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

                override suspend fun getAccountRequest(messageId: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    seenServerIds += serverIdOverride?.value
                    return nextGet
                }

                override suspend fun useAccountRequest(messageId: String, body: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    seenServerIds += serverIdOverride?.value
                    return nextUse
                }

                override suspend fun declineAccountRequest(messageId: String, body: String, serverIdOverride: ServerId?): HomeNetworkResponse {
                    seenServerIds += serverIdOverride?.value
                    return nextDecline
                }
            }
        val client = RaftManagedMcpConnectApiClient(api)
        assertEquals(McpAccountRequestCallResult.NotAddressee, client.getAccountRequest("msg-1", ServerId("srv-1")))
        assertEquals(McpAccountRequestCallResult.Expired, client.useAccountRequest("msg-1", serverIdOverride = ServerId("srv-1")))
        val conflict = assertIs<McpAccountRequestCallResult.Conflict>(client.declineAccountRequest("msg-1", stopAsking = true, serverIdOverride = ServerId("srv-1")))
        assertEquals(MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE, conflict.serverCode)
        assertEquals(listOf<String?>("srv-1", "srv-1", "srv-1"), seenServerIds)

        nextDecline = HomeNetworkResponse(code = 204, bodyText = null)
        assertEquals(McpAccountRequestCallResult.Success(Unit), client.declineAccountRequest("msg-1"))
    }

    @Test
    fun parseUseOutcomeHandlesNotGivenReasonsAndUnknownReason() {
        val baseSubject =
            """
            "app":{"id":"app-notion","name":"Notion"},
            "agent":{"id":"$scoutAgentId","name":"Scout"},
            "agentIsYours":false,
            "agentOwner":{"userId":"$wendyUserId","displayName":"Wendy"}
            """.trimIndent()
        val cases =
            listOf(
                "uses_another_personal_account" to McpAccountRequestNotGivenReason.UsesAnotherPersonalAccount,
                "app_off_for_agent" to McpAccountRequestNotGivenReason.AppOffForAgent,
                "excluded_by_admin" to McpAccountRequestNotGivenReason.ExcludedByAdmin,
                "future_server_reason" to null,
            )
        for ((wireReason, expectedEnum) in cases) {
            val parsed =
                parseMcpAccountRequestUseOutcome(
                    """{$baseSubject,"outcome":"not_given","reason":"$wireReason"}"""
                )
            val notGiven = assertIs<McpAccountRequestUseOutcome.NotGiven>(parsed)
            assertEquals(wireReason, notGiven.reason)
            assertEquals(expectedEnum, McpAccountRequestNotGivenReason.fromWire(notGiven.reason))
            assertEquals("Notion", notGiven.subject.app.name)
            assertEquals("Scout", notGiven.subject.agent.name)
        }
        // Missing reason parses safely to empty string -> falls back to generic wording.
        val missingReason =
            assertIs<McpAccountRequestUseOutcome.NotGiven>(
                parseMcpAccountRequestUseOutcome("""{$baseSubject,"outcome":"not_given"}""")
            )
        assertEquals("", missingReason.reason)
        assertNull(McpAccountRequestNotGivenReason.fromWire(missingReason.reason))
    }

    @Test
    fun oauthStartBodyOmitsBlankOrNullConnectionName() {
        val omitted = Json.parseToJsonElement(buildMcpOAuthStartBody(McpOAuthStartRequest(kind = McpAccountKind.Personal, name = null))).jsonObject
        assertFalse("name" in omitted)
        assertEquals("personal", omitted["kind"]?.jsonPrimitive?.content)

        val blank = Json.parseToJsonElement(buildMcpOAuthStartBody(McpOAuthStartRequest(kind = McpAccountKind.Shared, name = "   "))).jsonObject
        assertFalse("name" in blank)

        val named = Json.parseToJsonElement(buildMcpOAuthStartBody(McpOAuthStartRequest(kind = McpAccountKind.Personal, name = "Notion"))).jsonObject
        assertEquals("Notion", named["name"]?.jsonPrimitive?.content)
    }
}
