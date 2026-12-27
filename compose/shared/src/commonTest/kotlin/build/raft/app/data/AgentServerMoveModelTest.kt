@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.members.resolveAgentServerMoveFlag
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.network.raftMobileApiRouteTemplate
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for moving an agent to another server on the same Computer
 * (`agent_server_move_v0`, `#wg-mobile-sync:#603`, botiverse/slock `#19920`/`#19923`,
 * `docs/contracts/agent-server-move.md`).
 */
class AgentServerMoveModelTest {
    private val agentId = MemberId("6f1c3b0e-1a2b-4c3d-8e9f-0a1b2c3d4e5f")

    private class FakeFeatureFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    private fun sampleMoveJson(
        state: String = "copying",
        endedAt: String? = null,
        failureCode: String? = null,
        includeTo: Boolean = true,
    ): String {
        val toField =
            if (includeTo) {
                """{"server":{"id":"srv-2","name":"Raft","slug":"raft"},"agentId":"agent-2","agentName":"atlas"}"""
            } else {
                "null"
            }
        val endedField = endedAt?.let { "\"$it\"" } ?: "null"
        val failureField = failureCode?.let { "\"$it\"" } ?: "null"
        return """{"move":{"id":"move-1","state":"$state","startedAt":"2026-12-24T10:00:00.000Z","deadlineAt":"2026-12-24T10:30:00.000Z","endedAt":$endedField,"failureCode":$failureField,"to":$toField}}"""
    }

    @Test
    fun parsesMoveEnvelopesTargetsAndCheckResponses() {
        val active = parseSharedAgentServerMoveEnvelope(sampleMoveJson(state = "copying"))
        assertEquals("move-1", active?.move?.id)
        assertEquals(AgentServerMoveState.Copying, active?.move?.state)
        assertEquals("srv-2", active?.move?.to?.server?.id)
        assertEquals("Raft", active?.move?.to?.server?.name)
        assertEquals("raft", active?.move?.to?.server?.slug)
        assertEquals("agent-2", active?.move?.to?.agentId)
        assertEquals("atlas", active?.move?.to?.agentName)

        val empty = parseSharedAgentServerMoveEnvelope("""{"move":null}""")
        assertEquals(AgentServerMoveEnvelope(move = null), empty)

        val nonInitiator = parseSharedAgentServerMoveEnvelope(sampleMoveJson(state = "stopping", includeTo = false))
        assertEquals(AgentServerMoveState.Stopping, nonInitiator?.move?.state)
        assertNull(nonInitiator?.move?.to)

        // Unknown state or malformed JSON is rejected cleanly.
        assertNull(parseSharedAgentServerMoveEnvelope(sampleMoveJson(state = "unknown_state")))
        assertNull(parseSharedAgentServerMoveEnvelope("not-json"))

        val targets =
            parseSharedAgentServerMoveTargets(
                """{"servers":[{"id":"srv-2","name":"Raft","slug":"raft"},{"id":"srv-3","name":"Other","slug":"other"}],"envVarNames":["FOO","BAR"]}"""
            )
        assertEquals(2, targets?.servers?.size)
        assertEquals("Raft", targets?.servers?.first()?.name)
        assertEquals(listOf("FOO", "BAR"), targets?.envVarNames)

        val check =
            parseSharedAgentServerMoveCheck(
                """{"server":{"id":"srv-2","name":"Raft","slug":"raft"},"computerName":"Mac Studio","nameAvailable":false}"""
            )
        assertEquals("Mac Studio", check?.computerName)
        assertEquals(false, check?.nameAvailable)
        assertNull(parseSharedAgentServerMoveCheck("""{"server":{"id":"srv-2"}}"""))
    }

    @Test
    fun apiClientSerializesAllFiveEndpointsAndParsesResponses() = runTest {
        val network = ScriptedAgentControlsNetworkClient()
        val api = RaftAgentControlsApi(network)

        network.respond("GET", "agents/${agentId.value}/server-move", 200, sampleMoveJson(state = "stopping"))
        network.respond(
            "GET",
            "agents/${agentId.value}/server-move/targets",
            200,
            """{"servers":[{"id":"srv-2","name":"Raft","slug":"raft"}],"envVarNames":["OPENAI_API_KEY","DEBUG"]}""",
        )
        network.respond(
            "POST",
            "agents/${agentId.value}/server-move/check",
            200,
            """{"server":{"id":"srv-2","name":"Raft","slug":"raft"},"computerName":"Studio","nameAvailable":true}""",
        )
        network.respond("POST", "agents/${agentId.value}/server-move", 202, sampleMoveJson(state = "copying"))
        network.respond("POST", "agents/${agentId.value}/server-move/cancel", 200, sampleMoveJson(state = "canceled", endedAt = "2026-12-24T10:02:00.000Z"))

        val status = assertIs<DataResult.Content<AgentServerMoveView?>>(api.fetchServerMove(agentId)).data
        assertEquals(AgentServerMoveState.Stopping, status?.state)

        val targets = assertIs<DataResult.Content<AgentServerMoveTargets>>(api.fetchServerMoveTargets(agentId)).data
        assertEquals(listOf("OPENAI_API_KEY", "DEBUG"), targets.envVarNames)

        val check = assertIs<DataResult.Content<AgentServerMoveCheck>>(api.checkServerMove(agentId, "srv-2", "atlas-2")).data
        assertTrue(check.nameAvailable)

        val started =
            assertIs<DataResult.Content<AgentServerMoveView?>>(
                api.startServerMove(agentId, "srv-2", "atlas-2", listOf("OPENAI_API_KEY"))
            ).data
        assertEquals(AgentServerMoveState.Copying, started?.state)

        val canceled = assertIs<DataResult.Content<AgentServerMoveView?>>(api.cancelServerMove(agentId, "move-1")).data
        assertEquals(AgentServerMoveState.Canceled, canceled?.state)

        val checkBody = Json.parseToJsonElement(network.requests[2].bodyText!!).jsonObject
        assertEquals("srv-2", checkBody.getValue("serverId").jsonPrimitive.content)
        assertEquals("atlas-2", checkBody.getValue("name").jsonPrimitive.content)

        val startBody = Json.parseToJsonElement(network.requests[3].bodyText!!).jsonObject
        assertEquals("srv-2", startBody.getValue("serverId").jsonPrimitive.content)
        assertEquals("atlas-2", startBody.getValue("name").jsonPrimitive.content)
        assertEquals(listOf("OPENAI_API_KEY"), startBody.getValue("envVarNames").jsonArray.map { it.jsonPrimitive.content })

        val cancelBody = Json.parseToJsonElement(network.requests[4].bodyText!!).jsonObject
        assertEquals("move-1", cancelBody.getValue("moveId").jsonPrimitive.content)
    }

    @Test
    fun refusalSentenceAccepts4xxHumanTextAndRejects4015xxCodesAndUnsafeText() {
        assertEquals(
            "Mac Studio is offline.",
            agentServerMoveRefusalSentence(
                DataResult.Error(
                    ScreenError(
                        code = AgentServerMoveErrorCodes.ComputerOffline,
                        serverMessage = "Mac Studio is offline.",
                        httpStatus = 409,
                    )
                )
            ),
        )
        // 403 NoPermission surfaces its refusal sentence (e.g. move_plan_required, move_target_forbidden).
        assertEquals(
            "Upgrade Raft to move agents there.",
            agentServerMoveRefusalSentence(
                DataResult.NoPermission(
                    PermissionBlocker(
                        code = AgentServerMoveErrorCodes.MovePlanRequired,
                        serverMessage = "Upgrade Raft to move agents there.",
                    )
                )
            ),
        )
        // 401 auth errors, 5xx errors, and transport errors (no HTTP status) never surface raw messages.
        assertNull(
            agentServerMoveRefusalSentence(
                DataResult.Error(ScreenError(code = "auth_required", serverMessage = "Sign in again.", httpStatus = 401))
            )
        )
        assertNull(
            agentServerMoveRefusalSentence(
                DataResult.NoPermission(PermissionBlocker(code = "auth_required", serverMessage = "Sign in again."))
            )
        )
        assertNull(
            agentServerMoveRefusalSentence(
                DataResult.Error(ScreenError(code = "http_500", serverMessage = "Database connection lost.", httpStatus = 500))
            )
        )
        assertNull(
            agentServerMoveRefusalSentence(
                DataResult.Error(ScreenError(code = "network_error", serverMessage = "Connection reset.", httpStatus = null))
            )
        )
        // Bare error codes, HTML, multiline strings, CLI flags, bidi controls, and >500-char payloads are rejected.
        assertNull(showableServerMoveRefusalSentence("computer_offline"))
        assertNull(showableServerMoveRefusalSentence("Line one\nLine two"))
        assertNull(showableServerMoveRefusalSentence("<b>Offline</b>"))
        assertNull(showableServerMoveRefusalSentence("Run raft agent move --force to retry."))
        assertNull(showableServerMoveRefusalSentence("Move refused \u202E now."))
        assertNull(showableServerMoveRefusalSentence("a".repeat(501)))
    }

    @Test
    fun shownWindowAndTargetUrlMatchContract() {
        val nowMs = 1_766_570_400_000L // 2025-12-24T10:00:00Z
        val to = AgentServerMoveDestinationView(AgentServerMoveServer("srv-2", "Raft", "raft team"), "agent/2", "atlas")
        val stopping = AgentServerMoveView("m1", AgentServerMoveState.Stopping, "2025-12-24T09:50:00Z", "2025-12-24T10:20:00Z", to = null)
        val failedRecentInitiator = AgentServerMoveView("m2", AgentServerMoveState.Failed, "2025-12-24T09:00:00Z", "2025-12-24T09:30:00Z", endedAt = "2025-12-24T09:05:00Z", to = to)
        val failedOld = failedRecentInitiator.copy(endedAt = "2025-12-23T09:59:59Z")
        val failedOtherManager = failedRecentInitiator.copy(to = null)
        val canceled = failedRecentInitiator.copy(state = AgentServerMoveState.Canceled)
        val completed = failedRecentInitiator.copy(state = AgentServerMoveState.Completed)

        assertTrue(isActiveServerMove(stopping))
        assertTrue(isAgentServerMoveShown(stopping, nowMs))
        assertTrue(isAgentServerMoveShown(failedRecentInitiator, nowMs))
        assertFalse(isAgentServerMoveShown(failedOld, nowMs))
        assertFalse(isAgentServerMoveShown(failedOtherManager, nowMs))
        assertFalse(isAgentServerMoveShown(canceled, nowMs))
        assertFalse(isAgentServerMoveShown(completed, nowMs))
        assertFalse(isAgentServerMoveShown(null, nowMs))

        assertEquals(
            "https://raft.example/s/raft%20team/agent/agent%2F2",
            agentServerMoveTargetUrl("https://raft.example/", to),
        )
        assertNull(agentServerMoveTargetUrl(null, to))
        assertNull(agentServerMoveTargetUrl("   ", to))
    }

    @Test
    fun watcherPollsActiveMovePreservesStateOnTransientErrorAndStopsWhenTerminal() = runTest {
        val network = ScriptedAgentControlsNetworkClient()
        val api = RaftAgentControlsApi(network)
        val watcher = AgentServerMoveWatcher(dataSource = api, scope = backgroundScope, pollMs = 5_000L)

        // Disabled watcher makes zero network requests.
        watcher.bind(agentId = agentId, enabled = false, rowMoving = false)
        runCurrent()
        assertEquals(0, network.requests.size)

        // Active move polls until terminal, surviving a transient 500 without clearing the active move.
        network.respond("GET", "agents/${agentId.value}/server-move", 200, sampleMoveJson(state = "stopping"))
        network.respond("GET", "agents/${agentId.value}/server-move", 500, """{"error":"temporary outage"}""")
        network.respond("GET", "agents/${agentId.value}/server-move", 200, sampleMoveJson(state = "copying"))
        network.respond(
            "GET",
            "agents/${agentId.value}/server-move",
            200,
            sampleMoveJson(state = "completed", endedAt = "2026-12-24T10:05:00.000Z"),
        )

        watcher.bind(agentId = agentId, enabled = true, rowMoving = true)
        runCurrent()
        assertEquals(1, network.requests.size)
        assertEquals(AgentServerMoveState.Stopping, watcher.state.value.move?.state)

        // Poll #2 fails transiently: previous active move stays visible and polling continues.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, network.requests.size)
        assertEquals(AgentServerMoveState.Stopping, watcher.state.value.move?.state)

        // Poll #3 advances to copying.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, network.requests.size)
        assertEquals(AgentServerMoveState.Copying, watcher.state.value.move?.state)

        // Poll #4 completes and stops polling.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(4, network.requests.size)
        assertEquals(AgentServerMoveState.Completed, watcher.state.value.move?.state)

        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(4, network.requests.size)

        // Switching agent clears previous move immediately.
        val otherAgent = MemberId("agent-other")
        network.respond("GET", "agents/${otherAgent.value}/server-move", 200, """{"move":null}""")
        watcher.bind(agentId = otherAgent, enabled = true, rowMoving = false)
        runCurrent()
        assertEquals(otherAgent, watcher.state.value.agentId)
        assertNull(watcher.state.value.move)

        // refresh() triggers an immediate re-read.
        watcher.refresh()
        runCurrent()
        assertEquals(6, network.requests.size)
        watcher.stop()
    }

    @Test
    fun flagIsRegisteredDefaultsOffAndFollowsServerAndDiagnosticsOverrides() = runTest {
        val server = ServerId("srv-1")
        assertEquals("agent_server_move_v0", AGENT_SERVER_MOVE_FEATURE_FLAG_KEY)
        assertTrue(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val flags =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$AGENT_SERVER_MOVE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    )
                )
            )
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        assertFalse(resolveAgentServerMoveFlag(flags, registry, server.value), "unresolved is OFF")
        flags.prefetch(server)
        assertTrue(resolveAgentServerMoveFlag(flags, registry, server.value))
        assertFalse(resolveAgentServerMoveFlag(flags, registry, "srv-2"), "another server stays OFF")
        assertFalse(resolveAgentServerMoveFlag(null, registry, server.value), "missing store is OFF")

        assertTrue(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        registry.setMode(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveAgentServerMoveFlag(flags, registry, server.value))
        registry.setMode(AGENT_SERVER_MOVE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(resolveAgentServerMoveFlag(flags, registry, "srv-2"))
    }

    @Test
    fun routeTemplateKeepsServerMovePathWords() {
        val id = "00000000-0000-4000-8000-000000000001"
        assertEquals("/api/agents/:id/server-move", raftMobileApiRouteTemplate("https://api.raft.build/api/agents/$id/server-move"))
        assertEquals("/api/agents/:id/server-move/targets", raftMobileApiRouteTemplate("https://api.raft.build/api/agents/$id/server-move/targets"))
        assertEquals("/api/agents/:id/server-move/check", raftMobileApiRouteTemplate("https://api.raft.build/api/agents/$id/server-move/check"))
        assertEquals("/api/agents/:id/server-move/cancel", raftMobileApiRouteTemplate("https://api.raft.build/api/agents/$id/server-move/cancel"))
    }
}
