package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Wire contract tests for the unified IM bridge channel API (`botiverse/slock` `origin/staging`
 * `caa599f52`: `packages/shared/src/imBridges.ts`, `packages/server/src/routes/imBridgeChannel.ts`,
 * `packages/server/src/routes/imBridges.ts`).
 */
class ImBridgeChannelApiTest {
    @Test
    fun parsesChannelStateLenientlyIncludingUnknownFieldsAndFutureProviders() {
        val body =
            """
            {
              "channelId": "ch-1",
              "canManage": true,
              "extraTopLevel": "ignored",
              "link": {
                "provider": "feishu",
                "raftChannelId": "ch-1",
                "remoteConversation": {"id": "oc_123", "name": "Design group", "futureField": 42},
                "status": "paused",
                "reason": "manager_paused",
                "bindingId": "b-1",
                "bindingEpoch": 7,
                "extraLinkField": true
              },
              "providers": [
                {
                  "id": "slack",
                  "displayName": "Slack",
                  "usable": true,
                  "unusableReason": null,
                  "attentionReason": null,
                  "accountName": "Botiverse",
                  "conversationsPath": "/api/channels/ch-1/im-bridge/conversations?provider=slack",
                  "capabilities": {"pausable": false, "deliveriesList": false, "reauthorize": true, "replaceCredentials": false, "futureCap": true}
                },
                {
                  "id": "feishu",
                  "displayName": "Feishu",
                  "usable": false,
                  "unusableReason": "needs_attention",
                  "attentionReason": "reauth_required",
                  "accountName": "Acme Corp",
                  "conversationsPath": null,
                  "capabilities": {"pausable": true, "deliveriesList": true, "reauthorize": false, "replaceCredentials": true}
                },
                {
                  "id": "teams",
                  "displayName": "Microsoft Teams",
                  "usable": false,
                  "unusableReason": "brand_new_reason",
                  "capabilities": {}
                }
              ]
            }
            """.trimIndent()

        val parsed = assertNotNull(parseImBridgeChannelState(body))
        assertEquals("ch-1", parsed.channelId)
        assertTrue(parsed.canManage)
        val link = assertNotNull(parsed.link)
        assertEquals(IM_BRIDGE_PROVIDER_FEISHU, link.provider)
        assertEquals("oc_123", link.remoteConversation.id)
        assertEquals("Design group", link.remoteConversation.name)
        assertEquals(ImBridgeLinkStatus.Paused, link.status)
        assertEquals("manager_paused", link.reason)
        assertEquals("b-1", link.bindingId)
        assertEquals(7L, link.bindingEpoch)

        assertEquals(3, parsed.providers.size)
        assertEquals(false, parsed.providers[0].capabilities.pausable)
        assertEquals("Botiverse", parsed.providers[0].accountName)
        assertEquals(ImBridgeChannelUnusableReason.NeedsAttention, parsed.providers[1].unusableReason)
        assertEquals(true, parsed.providers[1].capabilities.pausable)
        assertEquals("teams", parsed.providers[2].id)
        assertEquals(ImBridgeChannelUnusableReason.Unknown, parsed.providers[2].unusableReason)
    }

    @Test
    fun encodesLinkRequestStrictlyOmittingReplacesWhenAbsentAndIncludingItWhenReplacing() {
        val fresh =
            encodeImBridgeChannelLinkRequest(
                ImBridgeChannelLinkRequest(
                    provider = IM_BRIDGE_PROVIDER_SLACK,
                    conversationId = " C0123 ",
                    replaces = null,
                )
            )
        val freshObj = Json.parseToJsonElement(fresh).jsonObject
        assertEquals(setOf("provider", "conversationId"), freshObj.keys)
        assertEquals("slack", freshObj["provider"]!!.jsonPrimitive.content)
        assertEquals("C0123", freshObj["conversationId"]!!.jsonPrimitive.content)

        val replacing =
            encodeImBridgeChannelLinkRequest(
                ImBridgeChannelLinkRequest(
                    provider = IM_BRIDGE_PROVIDER_FEISHU,
                    conversationId = "oc_999",
                    replaces = ImBridgeLinkRef(bindingId = "b-old", bindingEpoch = 3L),
                )
            )
        val replacingObj = Json.parseToJsonElement(replacing).jsonObject
        assertEquals(setOf("provider", "conversationId", "replaces"), replacingObj.keys)
        val replacesObj = replacingObj["replaces"]!!.jsonObject
        assertEquals("b-old", replacesObj["bindingId"]!!.jsonPrimitive.content)
        assertEquals(3L, replacesObj["bindingEpoch"]!!.jsonPrimitive.long)
    }

    @Test
    fun parsesAll409RefusalShapesAndScrubsAuthAnd5xxResponses() {
        val genericChanged =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"im_bridge_link_changed","error":"This channel's link changed."}""",
                )
            )
        assertTrue(genericChanged.isLinkChanged())
        assertFalse(genericChanged.isConnectionChanged())
        assertNull(genericChanged.conversationRefusal())

        val connectionChanged =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText =
                        """{"ok":false,"code":"im_bridge_link_changed","reason":"connection_changed","error":"The Feishu connection was just updated."}""",
                )
            )
        assertTrue(connectionChanged.isLinkChanged())
        assertTrue(connectionChanged.isConnectionChanged())
        assertEquals(IM_BRIDGE_REASON_CONNECTION_CHANGED, connectionChanged.reason)

        val taken =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"im_bridge_conversation_linked_elsewhere","error":"Already linked."}""",
                )
            )
        assertEquals(ImBridgeConversationRefusal.Taken, taken.conversationRefusal())

        val unavailable =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"im_bridge_conversation_unavailable","error":"Unavailable."}""",
                )
            )
        assertEquals(ImBridgeConversationRefusal.Unavailable, unavailable.conversationRefusal())

        val statementRequired =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"feishu_group_msg_statement_required","error":"Confirm statement."}""",
                )
            )
        assertTrue(statementRequired.isConnectionRefusal())

        val providerAttention =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"im_bridge_provider_needs_attention","error":"Fix connection."}""",
                )
            )
        assertTrue(providerAttention.isConnectionRefusal())

        val serverError =
            parseImBridgeApiError(
                HomeNetworkResponse(
                    code = 503,
                    bodyText = null,
                    errorBodyText = """{"ok":false,"code":"internal_sql","reason":"connection_changed","error":"SQL panic"}""",
                    responseHeaders = mapOf("X-Trace-Id" to listOf("1234567890abcdef1234567890abcdef")),
                )
            )
        assertNull(serverError.serverMessage)
        assertNull(serverError.reason)
        assertTrue(serverError.retryable)
        assertEquals("1234567890abcdef1234567890abcdef", serverError.traceId)
    }

    @Test
    fun clientCallsUnifiedEndpointsWithExactMethodsPathsQueriesAndBodies() = runBlocking {
        val network =
            FakeNetwork(
                mapOf(
                    "GET channels/ch-1/im-bridge" to """{"channelId":"ch-1","canManage":true,"link":null,"providers":[]}""",
                    "GET channels/ch-1/im-bridge/conversations?provider=feishu" to
                        """{"provider":"feishu","conversations":[{"id":"oc_1","name":"Ops","available":true,"unavailableReason":null,"current":false}]}""",
                    "PUT channels/ch-1/im-bridge" to
                        """{"outcome":"linked","waitingReason":null,"link":{"provider":"feishu","raftChannelId":"ch-1","remoteConversation":{"id":"oc_1","name":"Ops"},"status":"syncing","reason":null,"bindingId":"b-1","bindingEpoch":1}}""",
                    "POST channels/ch-1/im-bridge/pause" to """{"outcome":"paused","waitingReason":null,"link":null}""",
                    "POST channels/ch-1/im-bridge/resume" to """{"outcome":"resumed","waitingReason":null,"link":null}""",
                    "DELETE channels/ch-1/im-bridge" to """{"outcome":"unlinked","waitingReason":null,"link":null}""",
                )
            )
        val client = RealImBridgeChannelClient(network, ServerId("srv-1"))
        val channelId = ChannelId("ch-1")
        val seen = ImBridgeLinkRef(bindingId = "b-1", bindingEpoch = 2L)

        assertIs<ImBridgeApiResult.Success<ImBridgeChannelState>>(client.channelState(channelId))
        val convos = assertIs<ImBridgeApiResult.Success<ImBridgeConversationsPage>>(client.conversations(channelId, IM_BRIDGE_PROVIDER_FEISHU)).data
        assertEquals(listOf("oc_1"), convos.conversations.map { it.id })
        val linked =
            assertIs<ImBridgeApiResult.Success<ImBridgeChannelLinkResult>>(
                client.link(channelId, ImBridgeChannelLinkRequest(IM_BRIDGE_PROVIDER_FEISHU, "oc_1", replaces = seen))
            ).data
        assertEquals(ImBridgeChannelLinkOutcome.Linked, linked.outcome)
        assertEquals(ImBridgeLinkStatus.Syncing, linked.link?.status)
        assertEquals(
            ImBridgeChannelLinkOutcome.Paused,
            assertIs<ImBridgeApiResult.Success<ImBridgeChannelLinkResult>>(client.pause(channelId, seen)).data.outcome,
        )
        assertEquals(
            ImBridgeChannelLinkOutcome.Resumed,
            assertIs<ImBridgeApiResult.Success<ImBridgeChannelLinkResult>>(client.resume(channelId, seen)).data.outcome,
        )
        assertEquals(
            ImBridgeChannelLinkOutcome.Unlinked,
            assertIs<ImBridgeApiResult.Success<ImBridgeChannelLinkResult>>(client.unlink(channelId, seen)).data.outcome,
        )

        assertEquals(
            listOf(
                "GET channels/ch-1/im-bridge",
                "GET channels/ch-1/im-bridge/conversations?provider=feishu",
                "PUT channels/ch-1/im-bridge",
                "POST channels/ch-1/im-bridge/pause",
                "POST channels/ch-1/im-bridge/resume",
                "DELETE channels/ch-1/im-bridge",
            ),
            network.calls,
        )
        for (idx in listOf(3, 4, 5)) {
            val body = Json.parseToJsonElement(network.bodies[idx]!!).jsonObject
            assertEquals("b-1", body["expectedBindingId"]!!.jsonPrimitive.content)
            assertEquals(2L, body["expectedBindingEpoch"]!!.jsonPrimitive.long)
        }
    }

    private class FakeNetwork(
        private val responses: Map<String, String>,
    ) : RaftNetworkClient {
        val calls = mutableListOf<String>()
        val bodies = mutableListOf<String?>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            val queryPart =
                if (query.isEmpty()) "" else "?" + query.joinToString("&") { (k, v) -> "$k=$v" }
            val key = "$method ${path.trim('/')}$queryPart"
            calls += key
            bodies += bodyText
            return HomeNetworkResponse(code = 200, bodyText = responses[key] ?: error("Unexpected request: $key"))
        }
    }
}
