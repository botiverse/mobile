package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs every case of the vendored shared action-card.v1 vector (botiverse/slock 3dc90b9e, schemaVersion 15 (an
 * `agent:create_external` card's Create agent executes; the dialog is its secondary open)
 * `packages/shared/src/actionCard.v1.vector.json`, pinned by scripts/check_action_card_v1_vector.sh)
 * through the Kotlin read parse, strip, Msg rendering and client form checks. Compared as JSON
 * values: key order is irrelevant, an absent key differs from a null one. Emit-mode verdicts are
 * the server's and are not run here.
 */
class ActionCardSpecVectorTest {
    private val vectorBytes by lazy { resource("/actioncard/actionCard.v1.vector.json") }
    private val vector by lazy { Json.parseToJsonElement(vectorBytes.decodeToString()).jsonObject }
    private val capabilitySets by lazy {
        vector.getValue("capabilitySets").jsonObject.mapValues { (_, set) -> set.jsonArray.map { it.jsonPrimitive.content } }
    }

    @Test
    fun capabilitiesMatchTheSharedListAndTheAppDeclaresOnlyKnownOnes() {
        assertEquals(ACTION_CARD_SPEC_CAPABILITIES, capabilitySets.getValue("all"))
        assertTrue(ACTION_CARD_SPEC_CAPABILITIES.containsAll(RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertTrue("card.v1" in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertTrue("close.v1" in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertTrue("intent.invite_external" in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertTrue("intent.migrate_agent_batch_progress" in RAFT_APP_ACTION_CARD_CAPABILITIES)
        // schemaVersion 12 (`slock#18291`): mobile declares `intent.mcp_account_connect` and opens
        // the native personal MCP Connect / Agent Choice dialog on addressed connect cards.
        assertTrue(ActionCardSpecIntent.McpAccountConnect.capability in ACTION_CARD_SPEC_CAPABILITIES)
        assertTrue(ActionCardSpecIntent.McpAccountConnect.capability in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertEquals(ACTION_CARD_SPEC_CAPABILITIES, RAFT_APP_ACTION_CARD_CAPABILITIES)
        val mcpCase = vector.getValue("cards").jsonArray.map { it.jsonObject }.single { it.string("name") == "open_mcp_account_connect" }
        val mcpParsed = checkNotNull(parseActionCardSpec(mcpCase.getValue("card")))
        val mcpStrippedForApp = stripActionCardSpec(mcpParsed, RAFT_APP_ACTION_CARD_CAPABILITIES)?.toJsonObject() ?: JsonNull
        assertEquals(mcpCase.getValue("strip").jsonObject.getValue("all"), mcpStrippedForApp)
        val resultMcpCase = vector.getValue("cards").jsonArray.map { it.jsonObject }.single { it.string("name") == "result_open_mcp_account_connect" }
        assertEquals(null, parseActionCardSpec(resultMcpCase.getValue("card")))
        // schemaVersion 13 / 14 (`slock#18640`, `#18809`): an `agent:create_external` card's Create
        // agent opens the native dialog; its done result's Cancel login is a result intent.
        assertTrue(ActionCardSpecIntent.CreateExternalAgent.capability in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertTrue(ActionCardSpecIntent.CancelExternalAgentLogin.capability in RAFT_APP_ACTION_CARD_CAPABILITIES)
        assertTrue(ActionCardSpecIntent.CancelExternalAgentLogin.resultOnly)
        assertTrue(!ActionCardSpecIntent.CreateExternalAgent.resultOnly)
        // schemaVersion 15 (`slock#19025`): Create agent is the card's execute, the dialog its
        // secondary open; the App keeps both buttons.
        val oneTapCase = vector.getValue("cards").jsonArray.map { it.jsonObject }.single { it.string("name") == "create_external_agent_execute_and_edit" }
        val oneTapParsed = checkNotNull(parseActionCardSpec(oneTapCase.getValue("card")))
        val oneTapStrippedForApp = stripActionCardSpec(oneTapParsed, RAFT_APP_ACTION_CARD_CAPABILITIES)?.toJsonObject() ?: JsonNull
        assertEquals(oneTapCase.getValue("strip").jsonObject.getValue("all"), oneTapStrippedForApp)
    }

    @Test
    fun everyCardCaseReadsAndStripsAsTheSharedParse() {
        val failures = mutableListOf<String>()
        var accepted = 0
        var rejected = 0
        var strips = 0
        for (case in vector.getValue("cards").jsonArray.map { it.jsonObject }) {
            val name = case.string("name")
            val (card, issue) = actionCardSpecIssue(case.getValue("card"))
            when (case.string("read")) {
                "accept" -> {
                    if (card == null) {
                        failures += "$name: refused ($issue), the shared read accepts it"
                        continue
                    }
                    case["parsed"]?.let { parsed ->
                        if (card.toJsonObject() != parsed) failures += "$name: parsed ${card.toJsonObject()} != $parsed"
                    }
                    case["strip"]?.jsonObject?.forEach { (set, expected) ->
                        val stripped = stripActionCardSpec(card, capabilitySets.getValue(set))?.toJsonObject() ?: JsonNull
                        if (stripped != expected) failures += "$name: strip[$set] $stripped != $expected" else strips++
                    }
                    accepted++
                }
                "reject" -> if (card != null) failures += "$name: accepted, the shared read refuses it" else rejected++
                else -> failures += "$name: unknown verdict"
            }
        }
        assertEquals(emptyList(), failures)
        assertEquals(listOf(111, 162), listOf(accepted, rejected))
        assertEquals(vector.getValue("cards").jsonArray.sumOf { it.jsonObject["strip"]?.jsonObject?.size ?: 0 }, strips)
    }

    @Test
    fun everyFormValueCaseGivesTheSharedClientIssues() {
        val cases = vector.getValue("formValues").jsonArray.map { it.jsonObject }
        for (case in cases) {
            val form = checkNotNull(parseActionCardSpecForm(case.getValue("form"))) { "${case.string("name")}: form refused" }
            assertEquals(
                case.getValue("client"),
                JsonArray(checkActionCardFormValuesJson(form, case.getValue("values")).map { it.toJsonObject() }),
                case.string("name"),
            )
        }
        assertEquals(25, cases.size)
    }

    @Test
    fun everyMessageCaseRendersTheSharedSegments() {
        val cases = vector.getValue("messages").jsonArray.map { it.jsonObject }
        for (case in cases) {
            val msg = checkNotNull(parseActionCardSpecMsg(case.getValue("msg"))) { "${case.string("name")}: Msg refused" }
            assertEquals(
                case.getValue("segments"),
                JsonArray(renderActionCardMsg(msg, case.string("locale")).map { it.toJsonObject() }),
                case.string("name"),
            )
        }
        assertEquals(13, cases.size)
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}
