@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.members

import build.raft.app.data.AGENT_DM_POLICY_FEATURE_FLAG_KEY
import build.raft.app.data.AgentDmPolicyChoice
import build.raft.app.data.AgentDmPolicyDirection
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.buildAgentDmPolicyPatchBody
import build.raft.app.model.ServerId
import build.raft.app.network.raftMobileApiRouteTemplate
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Agent-to-agent DM settings on the agent page (`agent_dm_policy_v0`, `#wg-mobile-sync:#588`),
 * checked against botiverse/slock `bdc6574ed` (`packages/server/src/routes/agents.ts:4232`,
 * web `packages/web/src/features/agent/agentDmPolicyApi.ts`).
 */
class AgentDmPolicyModelTest {

    private class FakeFeatureFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    @Test
    fun flagIsRegisteredDefaultsOffAndFollowsTheServerAndDiagnosticsOverrides() = runTest {
        val server = ServerId("srv-1")
        assertEquals("agent_dm_policy_v0", AGENT_DM_POLICY_FEATURE_FLAG_KEY)
        assertTrue(AGENT_DM_POLICY_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_DM_POLICY_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_DM_POLICY_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val flags =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$AGENT_DM_POLICY_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    )
                )
            )
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        assertFalse(resolveAgentDmPolicyFlag(flags, registry, server.value), "unresolved is OFF")
        flags.prefetch(server)
        assertTrue(resolveAgentDmPolicyFlag(flags, registry, server.value))
        assertFalse(resolveAgentDmPolicyFlag(flags, registry, "srv-2"), "another server stays OFF")
        assertFalse(resolveAgentDmPolicyFlag(null, registry, server.value), "no flags store is OFF")

        assertTrue(AGENT_DM_POLICY_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        registry.setMode(AGENT_DM_POLICY_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveAgentDmPolicyFlag(flags, registry, server.value))
        registry.setMode(AGENT_DM_POLICY_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(resolveAgentDmPolicyFlag(flags, registry, "srv-2"))
    }

    @Test
    fun eachChoiceSendsOnlyItsFieldWithNullForDefault() {
        fun body(direction: AgentDmPolicyDirection, choice: AgentDmPolicyChoice) =
            Json.parseToJsonElement(buildAgentDmPolicyPatchBody(direction, choice)).jsonObject

        // Default puts the agent back on the server default: the key is sent, as JSON null.
        val reset = body(AgentDmPolicyDirection.Send, AgentDmPolicyChoice.Default)
        assertEquals(setOf("sendOverride"), reset.keys)
        assertEquals(JsonNull, reset["sendOverride"])

        val on = body(AgentDmPolicyDirection.Send, AgentDmPolicyChoice.On)
        assertEquals(setOf("sendOverride"), on.keys)
        assertEquals(JsonPrimitive(true), on["sendOverride"])

        val off = body(AgentDmPolicyDirection.Receive, AgentDmPolicyChoice.Off)
        assertEquals(setOf("receiveOverride"), off.keys)
        assertEquals(JsonPrimitive(false), off["receiveOverride"])
    }

    @Test
    fun routeTemplateKeepsTheDmPolicyWord() {
        assertEquals(
            "/api/agents/:id/dm-policy",
            raftMobileApiRouteTemplate("https://api.raft.build/api/agents/00000000-0000-4000-8000-000000000001/dm-policy"),
        )
    }
}
